#!/usr/bin/env python3
"""Generate the minimal compiled-policy example without third-party dependencies."""

import argparse
import json
from pathlib import Path


def ip_space(name, value):
    return {"name": name, "value": {"type": "ip", "value": value}}


def rule(rule_id, line_order, role, source, destination, action="PERMIT", **headers):
    result = {
        "id": rule_id,
        "lineOrder": line_order,
        "action": action,
        "sourceIpSpace": {"type": "reference", "name": source},
        "destinationIpSpace": {"type": "reference", "name": destination},
        "compilationRole": role,
        "description": "Compiled Nutanix Flow Web to Database policy",
        "primarySourceRule": {
            "id": "bde0a52d-78af-4e77-bf53-25901d674376",
            "name": "Web to Database",
            "type": "NUTANIX_FLOW_RULE",
        },
        "sourceObjects": [],
    }
    result.update(headers)
    return result


def endpoint(node_id, hostname, address, gateway):
    return {
        "id": node_id,
        "hostname": hostname,
        "sourcePlatform": "GENERIC",
        "syntheticRole": "VIRTUAL_ROUTER",
        "vrfs": [{"name": "default"}],
        "interfaces": [{"name": "eth0", "vrf": "default", "address": address}],
        "ipSpaces": [],
        "acls": [],
        "staticRoutes": [{"network": "0.0.0.0/0", "vrf": "default", "nextHopIp": gateway, "administrativeCost": 1}],
    }


def document():
    source_rule = "bde0a52d-78af-4e77-bf53-25901d674376"
    policy = {
        "id": "nutanix-policy-boundary-1",
        "hostname": "policy-boundary",
        "sourcePlatform": "NUTANIX_FLOW",
        "syntheticRole": "DISTRIBUTED_FIREWALL",
        "sourceInstance": {"id": "prism-central-1"},
        "vrfs": [{"name": "default"}],
        "interfaces": [
            {"name": "web-side", "vrf": "default", "address": "10.10.10.1/24", "incomingFilter": "workload-policy"},
            {"name": "db-side", "vrf": "default", "address": "10.20.20.1/24", "incomingFilter": "workload-policy"},
        ],
        "ipSpaces": [ip_space("web", "10.10.10.10"), ip_space("database", "10.20.20.20")],
        "acls": [{
            "name": "workload-policy",
            "lines": [
                rule("web-to-db-sql", 10, "PRIMARY_FORWARD", "web", "database", ipProtocol="TCP", destinationPorts=[1433]),
                rule("db-to-web-sql-return", 20, "STATEFUL_RETURN_APPROXIMATION", "database", "web", ipProtocol="TCP", sourcePorts=[1433], derivedFromGeneratedRuleIds=["web-to-db-sql"]),
                rule("default-deny", 30, "DEFAULT_DENY", "web", "database", action="DENY"),
            ],
        }],
        "provenance": {"sourceRuleIds": [source_rule]},
    }
    return {
        "schemaVersion": "1.0",
        "snapshotId": "compiled-policy-example",
        "compiler": {"name": "compiled-policy-example", "version": "0.1.0"},
        "nodes": [endpoint("web-node", "web", "10.10.10.10/24", "10.10.10.1"), policy, endpoint("db-node", "database", "10.20.20.20/24", "10.20.20.1")],
        "layer1Edges": [
            {"id": "web-to-policy", "endpoint1": {"node": "web", "interface": "eth0"}, "endpoint2": {"node": "policy-boundary", "interface": "web-side"}},
            {"id": "policy-to-db", "endpoint1": {"node": "policy-boundary", "interface": "db-side"}, "endpoint2": {"node": "database", "interface": "eth0"}},
        ],
        "compatibility": {
            "supportedFeatures": ["ipv4", "stateless-acl", "stateful-return-approximation"],
            "partiallySupportedFeatures": [],
            "unsupportedFeatures": [],
            "warnings": [],
        },
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("output", type=Path, help="Snapshot configs/compiled-policy.json path")
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(document(), indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
