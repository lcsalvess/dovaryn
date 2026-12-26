#!/usr/bin/env python3
"""Query Sonatype Guide's OSS Index compatibility API from a trusted workflow.

The SBOM is untrusted input. This program accepts only bounded CycloneDX JSON
and Maven PURLs, sends requests to one fixed Sonatype endpoint, and never
executes content from the SBOM.
"""

from __future__ import annotations

import base64
import json
import math
import os
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

API_URL = "https://api.guide.sonatype.com/api/v3/component-report"
MAX_SBOM_BYTES = 20 * 1024 * 1024
MAX_COMPONENTS = 5_000
MAX_PURL_LENGTH = 2_048
BATCH_SIZE = 128
MAX_RESPONSE_BYTES = 20 * 1024 * 1024
PURL_PATTERN = re.compile(
    r"^pkg:maven/[A-Za-z0-9._~%+-]+/[A-Za-z0-9._~%+-]+"
    r"@[A-Za-z0-9._~%+-]+"
    r"(?:\?[A-Za-z0-9._~%+!$&'()*+,;=:@/?%-]*)?"
    r"(?:#[A-Za-z0-9._~%+!$&'()*+,;=:@/?%-]*)?$"
)


class ScanError(Exception):
    """Raised when input validation or the remote scan fails."""


def collect_components(components: Any) -> tuple[list[str], int]:
    if not isinstance(components, list):
        raise ScanError("CycloneDX components must be a JSON array.")

    purls: set[str] = set()
    visited = 0
    pending: list[tuple[dict[str, Any], int]] = []
    for component in components:
        if not isinstance(component, dict):
            raise ScanError("CycloneDX contains a non-object component.")
        pending.append((component, 0))

    while pending:
        component, depth = pending.pop()
        visited += 1
        if visited > MAX_COMPONENTS:
            raise ScanError(f"SBOM exceeds the {MAX_COMPONENTS} component limit.")
        if depth > 20:
            raise ScanError("SBOM component nesting exceeds the supported depth.")

        purl = component.get("purl")
        if purl is not None:
            if (
                not isinstance(purl, str)
                or len(purl) > MAX_PURL_LENGTH
                or not PURL_PATTERN.fullmatch(purl)
            ):
                raise ScanError("SBOM contains an invalid or unsupported Maven PURL.")
            purls.add(purl)

        nested = component.get("components", [])
        if not isinstance(nested, list):
            raise ScanError("Nested CycloneDX components must be a JSON array.")
        for child in nested:
            if not isinstance(child, dict):
                raise ScanError("SBOM contains a non-object nested component.")
            pending.append((child, depth + 1))

    if not purls:
        raise ScanError("SBOM did not contain any versioned Maven PURLs.")
    return sorted(purls), visited


def load_sbom(path: Path) -> tuple[list[str], int]:
    try:
        size = path.stat().st_size
    except OSError as exc:
        raise ScanError("The expected SBOM file is missing.") from exc

    if size <= 0 or size > MAX_SBOM_BYTES:
        raise ScanError("SBOM size is empty or exceeds the 20 MiB limit.")

    try:
        document = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        raise ScanError("SBOM is not valid UTF-8 JSON.") from exc

    if not isinstance(document, dict):
        raise ScanError("SBOM root must be a JSON object.")
    if document.get("bomFormat") != "CycloneDX":
        raise ScanError("SBOM format is not CycloneDX.")
    if document.get("specVersion") not in {"1.4", "1.5", "1.6", "1.7"}:
        raise ScanError("Unsupported CycloneDX specification version.")

    return collect_components(document.get("components"))


def request_batch(purls: list[str], username: str, token: str) -> list[dict[str, Any]]:
    credentials = base64.b64encode(f"{username}:{token}".encode("utf-8")).decode("ascii")
    body = json.dumps({"coordinates": purls}, separators=(",", ":")).encode("utf-8")
    request = urllib.request.Request(
        API_URL,
        data=body,
        headers={
            "Authorization": f"Basic {credentials}",
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "Dovaryn-Dependabot-Sonatype-Scan/1.0",
        },
        method="POST",
    )

    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                payload = response.read(MAX_RESPONSE_BYTES + 1)
                if len(payload) > MAX_RESPONSE_BYTES:
                    raise ScanError("Sonatype response exceeds the 20 MiB limit.")
            break
        except urllib.error.HTTPError as exc:
            if exc.code in {429, 500, 502, 503, 504} and attempt < 3:
                time.sleep(2 ** attempt)
                continue
            raise ScanError(f"Sonatype Guide API returned HTTP {exc.code}.") from exc
        except (urllib.error.URLError, TimeoutError) as exc:
            if attempt < 3:
                time.sleep(2 ** attempt)
                continue
            raise ScanError("Sonatype Guide API request failed after retries.") from exc
    else:
        raise ScanError("Sonatype Guide API request failed.")

    try:
        reports = json.loads(payload)
    except (UnicodeError, json.JSONDecodeError) as exc:
        raise ScanError("Sonatype Guide returned invalid JSON.") from exc

    if not isinstance(reports, list) or len(reports) != len(purls):
        raise ScanError("Sonatype Guide returned an incomplete or unexpected component report.")
    if any(not isinstance(report, dict) for report in reports):
        raise ScanError("Sonatype Guide returned an invalid component report.")
    return reports


def main() -> int:
    sbom_path = Path(os.environ.get("SBOM_PATH", ""))
    report_path = Path(os.environ.get("REPORT_PATH", "sonatype-guide-report.json"))
    token = os.environ.get("SONATYPE_GUIDE_PAT", "")
    username = os.environ.get("SONATYPE_GUIDE_USERNAME", "dependabot[bot]")
    try:
        threshold = float(os.environ.get("CVSS_THRESHOLD", "7.0"))
    except ValueError as exc:
        raise ScanError("CVSS_THRESHOLD must be numeric.") from exc

    if not token:
        raise ScanError("SONATYPE_GUIDE_PAT is not configured in the trusted Environment.")
    if not 0.0 <= threshold <= 10.0:
        raise ScanError("CVSS_THRESHOLD must be between 0.0 and 10.0.")

    purls, component_count = load_sbom(sbom_path)
    print(f"Validated {component_count} SBOM components and {len(purls)} unique Maven PURLs.")

    reports: list[dict[str, Any]] = []
    for offset in range(0, len(purls), BATCH_SIZE):
        batch = purls[offset : offset + BATCH_SIZE]
        reports.extend(request_batch(batch, username, token))
        print(f"Queried {min(offset + len(batch), len(purls))}/{len(purls)} components.")

    findings: list[dict[str, Any]] = []
    unscored_findings: list[dict[str, Any]] = []
    for component in reports:
        coordinates = component.get("coordinates")
        vulnerabilities = component.get("vulnerabilities")
        if not isinstance(coordinates, str) or not coordinates.strip() or not isinstance(vulnerabilities, list):
            raise ScanError("Sonatype response is missing component coordinates or vulnerabilities.")
        for vulnerability in vulnerabilities:
            if not isinstance(vulnerability, dict):
                raise ScanError("Sonatype response contains an invalid vulnerability record.")
            raw_score = vulnerability.get("cvssScore")
            try:
                score = float(raw_score) if raw_score is not None else None
            except (TypeError, ValueError):
                score = None
            finding = {
                "coordinates": coordinates,
                "id": vulnerability.get("id"),
                "cve": vulnerability.get("cve"),
                "title": vulnerability.get("title") or vulnerability.get("displayName"),
                "cvssScore": score,
                "reference": vulnerability.get("reference"),
            }
            if score is None or not math.isfinite(score):
                # Do not silently treat an advisory with a missing or invalid score as safe.
                unscored_findings.append(finding)
            elif not 0.0 <= score <= 10.0:
                raise ScanError("Sonatype returned a CVSS score outside the valid 0.0–10.0 range.")
            elif score >= threshold:
                findings.append(finding)

    report = {
        "scanner": "Sonatype Guide OSS Index compatibility API",
        "api": API_URL,
        "threshold": threshold,
        "componentsInSbom": component_count,
        "uniqueMavenPurls": len(purls),
        "componentsReported": len(reports),
        "highOrCriticalFindings": len(findings),
        "unscoredFindings": len(unscored_findings),
        "findings": findings,
        "unscoredAdvisories": unscored_findings,
    }
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as summary:
            summary.write("## Sonatype Guide — Dependabot dependency scan\n\n")
            summary.write(f"- SBOM components: **{component_count}**\n")
            summary.write(f"- Unique Maven PURLs queried: **{len(purls)}**\n")
            summary.write(f"- CVSS threshold: **{threshold:.1f}**\n")
            summary.write(f"- Findings at or above threshold: **{len(findings)}**\n")
            if findings:
                summary.write("\n| CVSS | Component | Advisory | Title |\n|---:|---|---|---|\n")
                for finding in sorted(findings, key=lambda item: item["cvssScore"], reverse=True):
                    title = str(finding.get("title") or "Unspecified").replace("|", "\\|").replace("\n", " ")
                    advisory = finding.get("cve") or finding.get("id") or "—"
                    summary.write(
                        f"| {finding['cvssScore']:.1f} | {finding['coordinates']} | "
                        f"{advisory} | {title} |\n"
                    )

    if findings or unscored_findings:
        print(
            f"::error::Sonatype Guide found {len(findings)} findings with CVSS >= "
            f"{threshold:.1f} and {len(unscored_findings)} advisories without a CVSS score."
        )
        return 1

    print(f"Sonatype Guide found no vulnerabilities with CVSS >= {threshold:.1f}.")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ScanError as exc:
        print(f"::error::{exc}", file=sys.stderr)
        raise SystemExit(2)
