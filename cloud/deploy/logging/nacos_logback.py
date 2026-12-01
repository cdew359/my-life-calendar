#!/usr/bin/env python3
"""Adapt the deployed Nacos XML while retaining its logger/appender routing."""

import argparse
from pathlib import Path
import xml.etree.ElementTree as ET


def configure(source):
    """Apply daily compressed archives and six historical calendar days."""
    root = ET.fromstring(source)
    for child in list(root):
        if child.tag == "springProperty" and child.get("name") == "logPath":
            index = list(root).index(child)
            root.remove(child)
            root.insert(
                index,
                ET.Element(
                    "property",
                    {"scope": "context", "name": "logPath", "value": "/home/nacos/logs"},
                ),
            )
    changed = 0
    for appender in root.findall("appender"):
        policy = appender.find("rollingPolicy")
        if policy is None:
            continue
        pattern = policy.find("fileNamePattern")
        if pattern is None or not pattern.text or "%d{yyyy-MM-dd}" not in pattern.text:
            raise ValueError("Unexpected Nacos archive pattern")
        pattern.text = pattern.text.replace("%d{yyyy-MM-dd}", "%d{yyyy-MM-dd,Asia/Shanghai}")
        if not pattern.text.endswith(".gz"):
            pattern.text += ".gz"
        for name, value in [
            ("maxHistory", "6"),
            ("maxFileSize", "20MB"),
            ("totalSizeCap", "128MB"),
            ("cleanHistoryOnStart", "true"),
        ]:
            element = policy.find(name)
            if element is None:
                element = ET.SubElement(policy, name)
            element.text = value
        changed += 1
    if not changed:
        raise ValueError("No rolling appenders found")
    ET.indent(root, space="  ")
    return ET.tostring(root, encoding="unicode")


def main():
    """Transform an explicitly supplied configuration, never edit an image in place."""
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    args.destination.write_text(configure(args.source.read_text()), encoding="utf-8")


if __name__ == "__main__":
    main()
