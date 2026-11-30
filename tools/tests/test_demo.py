"""Unit tests for the NOC live incident demo orchestrator."""

from __future__ import annotations

import sys
import unittest
from datetime import datetime, timezone
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parents[1]
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from actions.demo import (
    build_reset_messages,
    build_stage1_messages,
    build_stage2_messages,
    build_stage3_messages,
    select_demo_target,
)


class DemoScenarioTest(unittest.TestCase):
    def setUp(self) -> None:
        self.now = datetime(2026, 11, 30, 8, 0, 0, tzinfo=timezone.utc)
        self.graph = {
            "nodes": [
                {"id": "CORE-DN-01", "layer": "CORE", "site": "POP-DN-01", "status": "ACTIVE"},
                {"id": "AGG-DN-01", "layer": "AGGREGATION", "site": "POP-DN-01", "status": "ACTIVE"},
                {"id": "CORE-HN-01", "layer": "CORE", "site": "POP-HN-01", "status": "ACTIVE"},
                {"id": "AGG-HN-01", "layer": "AGGREGATION", "site": "POP-HN-01", "status": "ACTIVE"},
                {"id": "EXC-HN-01", "layer": "EXCHANGE", "site": "POP-HN-01", "status": "ACTIVE"},
            ],
            "links": [
                {
                    "linkId": "LNK-DN-01",
                    "sourceDeviceId": "CORE-DN-01",
                    "targetDeviceId": "AGG-DN-01",
                    "sourcePort": "Hu0/0/1",
                    "targetPort": "Xe0/0/1",
                    "operStatus": "UP",
                    "rxPowerDbm": -7.8,
                    "utilizationPercent": 32.0,
                    "isBackup": False,
                },
                {
                    "linkId": "LNK-HN-BACKUP",
                    "sourceDeviceId": "CORE-HN-01",
                    "targetDeviceId": "AGG-HN-01",
                    "sourcePort": "Hu0/0/2",
                    "targetPort": "Xe0/0/2",
                    "operStatus": "UP",
                    "rxPowerDbm": -9.0,
                    "utilizationPercent": 0.0,
                    "isBackup": True,
                },
                {
                    "linkId": "LNK-HN-EXCH",
                    "sourceDeviceId": "AGG-HN-01",
                    "targetDeviceId": "EXC-HN-01",
                    "sourcePort": "Xe0/1/0",
                    "targetPort": "Gi0/0/1",
                    "operStatus": "UP",
                    "rxPowerDbm": -9.4,
                    "utilizationPercent": 21.0,
                    "isBackup": False,
                },
                {
                    "linkId": "LNK-HN-PRIMARY",
                    "sourceDeviceId": "CORE-HN-01",
                    "targetDeviceId": "AGG-HN-01",
                    "sourcePort": "Hu0/0/1",
                    "targetPort": "Xe0/0/1",
                    "operStatus": "UP",
                    "rxPowerDbm": -8.1,
                    "utilizationPercent": 34.5,
                    "isBackup": False,
                },
            ],
        }

    def test_select_demo_target_prefers_primary_core_agg_link_in_preferred_site(self) -> None:
        target = select_demo_target(self.graph, preferred_site="POP-HN-01", now=self.now)

        self.assertEqual(target.incident_id, "INC-DEMO-20261130-080000")
        self.assertEqual(target.site, "POP-HN-01")
        self.assertEqual(target.primary_device, "AGG-HN-01")
        self.assertEqual(target.upstream_device, "CORE-HN-01")
        self.assertEqual(target.link_id, "LNK-HN-PRIMARY")
        self.assertEqual(target.primary_port, "Xe0/0/1")
        self.assertEqual(target.upstream_port, "Hu0/0/1")
        self.assertAlmostEqual(target.baseline_rx_power_dbm, -8.1)
        self.assertAlmostEqual(target.baseline_utilization_percent, 34.5)

    def test_select_demo_target_raises_when_no_healthy_uplink_exists(self) -> None:
        unhealthy = {
            "nodes": [{"id": "AGG-HN-01", "layer": "AGGREGATION", "status": "CRITICAL"}],
            "links": [],
        }
        with self.assertRaises(RuntimeError):
            select_demo_target(unhealthy, now=self.now)

    def test_stage_builders_emit_single_cause_fiber_cut_payloads(self) -> None:
        target = select_demo_target(self.graph, preferred_site="POP-HN-01", now=self.now)

        stage1 = build_stage1_messages(target, self.now)
        self.assertEqual([m["type"] for m in stage1], ["link.status", "node.status"])
        self.assertEqual(stage1[0]["payload"]["operStatus"], "DEGRADED")
        self.assertLess(stage1[0]["payload"]["rxPowerDbm"], -20.0)
        self.assertEqual(stage1[1]["payload"]["status"], "DEGRADED")

        stage2 = build_stage2_messages(target, self.now)
        self.assertEqual(
            [m["type"] for m in stage2],
            ["link.status", "node.status", "telemetry.snapshot", "incident.reported"],
        )
        self.assertEqual(stage2[0]["payload"]["operStatus"], "DOWN")
        self.assertEqual(stage2[1]["payload"]["status"], "CRITICAL")
        # Control plane remains healthy during physical fiber cut
        self.assertLess(stage2[2]["payload"]["cpuPercent"], 50.0)
        self.assertLess(stage2[2]["payload"]["temperatureCelsius"], 60.0)

        inc = stage2[3]["payload"]
        self.assertEqual(inc["id"], target.incident_id)
        self.assertEqual(inc["primaryDeviceId"], "AGG-HN-01")
        self.assertEqual(inc["alarms"][0]["faultCode"], "OPTICS_RX_POWER_LOW")

        stage3 = build_stage3_messages(target, self.now)
        self.assertEqual(len(stage3), 1)
        self.assertEqual(stage3[0]["type"], "alarm")
        self.assertEqual(stage3[0]["payload"]["incidentId"], target.incident_id)
        self.assertEqual(stage3[0]["payload"]["deviceId"], "CORE-HN-01")
        self.assertEqual(stage3[0]["payload"]["faultCode"], "BGP_FLAP")

    def test_build_reset_messages_resolves_incident_and_restores_health(self) -> None:
        msgs = build_reset_messages(
            incident_ids=["INC-DEMO-20261130-080000"],
            links=[{"linkId": "LNK-HN-PRIMARY", "rxPowerDbm": -8.1, "utilizationPercent": 34.5}],
            device_ids=["AGG-HN-01"],
            occurred_at=self.now,
        )

        self.assertEqual(
            [m["type"] for m in msgs],
            ["incident.status", "link.status", "node.status", "telemetry.snapshot"],
        )
        self.assertEqual(msgs[0]["payload"]["status"], "RESOLVED")
        self.assertEqual(msgs[1]["payload"]["operStatus"], "UP")
        self.assertAlmostEqual(msgs[1]["payload"]["rxPowerDbm"], -8.1)
        self.assertEqual(msgs[2]["payload"]["status"], "ACTIVE")
        self.assertEqual(msgs[3]["payload"]["operStatus"], "UP")


if __name__ == "__main__":
    unittest.main()
