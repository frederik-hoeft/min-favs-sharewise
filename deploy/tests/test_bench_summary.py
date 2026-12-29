"""Daemon-free accounting for the modulith benchmark report (P91A-T02)."""

import importlib.util
import json
import math
from pathlib import Path
import unittest


MODULE = Path(__file__).resolve().parents[1] / "bench" / "summary.py"
SPEC = importlib.util.spec_from_file_location("bench_summary", MODULE)
summary = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(summary)

PASSWORD = "bench-password-secret"
COOKIE = "__Host-sharewise-refresh=bench-cookie-secret"
ACCESS_TOKEN = "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiJiZW5jaCJ9.access-token-secret"
ATTESTATION = "eyJhbGciOiJFUzI1NiJ9.eyJhdHQiOiJncm91cCJ9.attestation-secret"
INVITATION = "invitation-token-secret"


def parameters(**overrides):
    values = summary.parse_parameters({})
    values.update(overrides)
    return values


def sample(window, series, latency, outcome=summary.SUCCESS):
    return {
        "window": window,
        "series": series,
        "latency_seconds": latency,
        "outcome": outcome,
    }


class ParseParametersTests(unittest.TestCase):
    def test_defaults_match_the_specification_table(self):
        parsed = summary.parse_parameters({})
        self.assertEqual(parsed["scenario"], "hot-spread")
        self.assertEqual(parsed["series"], ["hot", "spread"])
        self.assertEqual(parsed["groups"], 4)
        self.assertEqual(parsed["users"], 4)
        self.assertEqual(parsed["setup_expenses"], 2)
        self.assertEqual(parsed["setup_settlements"], 1)
        self.assertEqual(parsed["hot_expenses"], 8)
        self.assertEqual(parsed["hot_settlements"], 4)
        self.assertEqual(parsed["hot_groups"], 2)
        self.assertEqual(parsed["hot_workers"], 2)
        self.assertEqual(parsed["concurrency"], 4)
        self.assertEqual(parsed["warmup_seconds"], 60)
        self.assertEqual(parsed["duration_seconds"], 180)
        self.assertEqual(parsed["max_error_rate_percent"], 1)
        self.assertEqual(parsed["client_timeout_seconds"], 600)

    def test_environment_overrides_are_applied(self):
        parsed = summary.parse_parameters({
            "SHAREWISE_BENCH_SCENARIO": "hot-spread",
            "SHAREWISE_BENCH_GROUPS": "3",
            "SHAREWISE_BENCH_USERS": "5",
            "SHAREWISE_BENCH_SETUP_EXPENSES": "0",
            "SHAREWISE_BENCH_SETUP_SETTLEMENTS": "2",
            "SHAREWISE_BENCH_HOT_EXPENSES": "9",
            "SHAREWISE_BENCH_HOT_SETTLEMENTS": "3",
            "SHAREWISE_BENCH_HOT_GROUPS": "2",
            "SHAREWISE_BENCH_HOT_WORKERS": "2",
            "SHAREWISE_BENCH_CONCURRENCY": "5",
            "SHAREWISE_BENCH_WARMUP_SECONDS": "1.5",
            "SHAREWISE_BENCH_DURATION_SECONDS": "8",
            "SHAREWISE_BENCH_MAX_ERROR_RATE": "2.5",
        })
        self.assertEqual(parsed["scenario"], "hot-spread")
        self.assertEqual(parsed["groups"], 3)
        self.assertEqual(parsed["users"], 5)
        self.assertEqual(parsed["setup_expenses"], 0)
        self.assertEqual(parsed["concurrency"], 5)
        self.assertEqual(parsed["warmup_seconds"], 1.5)
        self.assertEqual(parsed["duration_seconds"], 8)
        self.assertEqual(parsed["max_error_rate_percent"], 2.5)

    def test_rejects_non_positive_duration_warmup_and_concurrency(self):
        for name, value in (
            ("SHAREWISE_BENCH_DURATION_SECONDS", "0"),
            ("SHAREWISE_BENCH_DURATION_SECONDS", "-1"),
            ("SHAREWISE_BENCH_WARMUP_SECONDS", "0"),
            ("SHAREWISE_BENCH_CONCURRENCY", "0"),
            ("SHAREWISE_BENCH_CONCURRENCY", "-2"),
        ):
            with self.subTest(name=name, value=value):
                with self.assertRaises(summary.ParameterError):
                    summary.parse_parameters({name: value})

    def test_rejects_group_and_user_counts_below_minima(self):
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({"SHAREWISE_BENCH_GROUPS": "1"})
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({"SHAREWISE_BENCH_GROUPS": "0"})
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({"SHAREWISE_BENCH_USERS": "1"})
        parsed = summary.parse_parameters({
            "SHAREWISE_BENCH_GROUPS": "2",
            "SHAREWISE_BENCH_USERS": "2",
        })
        self.assertEqual(parsed["groups"], 2)
        self.assertEqual(parsed["users"], 2)


class SummarizeTests(unittest.TestCase):
    def report(self, samples, **parameter_overrides):
        extra = {}
        if "infra_revision" in parameter_overrides:
            extra["infra_revision"] = parameter_overrides.pop("infra_revision")
            extra["infra_dirty"] = parameter_overrides.pop("infra_dirty", False)
        return summary.summarize(
            samples,
            launcher="compose",
            revision="abc1234",
            dirty=False,
            parameters=parameters(**parameter_overrides),
            **extra,
        )

    def test_only_measured_samples_contribute_and_series_stay_separate(self):
        samples = [
            sample(summary.SETUP, summary.HOT, 9.0),
            sample(summary.WARMUP, summary.HOT, 8.0),
            sample(summary.WARMUP, summary.SPREAD, 7.0),
            sample(summary.MEASURED, summary.HOT, 0.10),
            sample(summary.MEASURED, summary.HOT, 0.20),
            sample(summary.MEASURED, summary.HOT, 0.30, summary.HTTP_ERROR),
            sample(summary.MEASURED, summary.SPREAD, 0.40),
            sample(summary.MEASURED, summary.SPREAD, 1.00, summary.TIMEOUT),
        ]
        report = self.report(samples, duration_seconds=10, max_error_rate_percent=50)
        self.assertEqual(report["launcher"], "compose")
        self.assertEqual(report["scenario"], "hot-spread")
        self.assertEqual(report["revision"], "abc1234")
        self.assertFalse(report["dirty"])
        self.assertNotIn("infra_revision", report)
        self.assertNotIn("infra_dirty", report)
        self.assertEqual(report["percentile_method"], "nearest-rank")
        self.assertEqual(report["parameters"]["groups"], 4)
        self.assertEqual(report["hot"]["requests"], 3)
        self.assertEqual(report["hot"]["successes"], 2)
        self.assertEqual(report["hot"]["errors"], 1)
        self.assertEqual(report["hot"]["http_errors"], 1)
        self.assertEqual(report["hot"]["timeouts"], 0)
        self.assertEqual(report["hot"]["throughput"], 0.2)
        self.assertAlmostEqual(report["hot"]["error_rate"], 1 / 3)
        self.assertEqual(report["hot"]["latency"]["method"], "nearest-rank")
        self.assertEqual(report["hot"]["latency"]["p50"], 0.10)
        self.assertEqual(report["spread"]["requests"], 2)
        self.assertEqual(report["spread"]["successes"], 1)
        self.assertEqual(report["spread"]["timeouts"], 1)
        self.assertEqual(report["spread"]["errors"], 1)
        self.assertEqual(report["spread"]["throughput"], 0.1)
        self.assertEqual(report["spread"]["timeout_rate"], 0.5)
        self.assertTrue(report["ok"])

    def test_k3d_report_records_infrastructure_revision(self) -> None:
        samples = [
            sample(summary.MEASURED, summary.HOT, 0.10),
            sample(summary.MEASURED, summary.SPREAD, 0.20),
        ]
        report = self.report(
            samples,
            duration_seconds=10,
            max_error_rate_percent=50,
            infra_revision="abcdef1234",
            infra_dirty=True,
        )
        self.assertEqual(report["infra_revision"], "abcdef1234")
        self.assertTrue(report["infra_dirty"])
        self.assertTrue(report["ok"])

    def test_empty_measured_series_is_a_failed_run_without_zero_latency(self):
        samples = [
            sample(summary.SETUP, summary.HOT, 0.5),
            sample(summary.WARMUP, summary.SPREAD, 0.5),
            sample(summary.MEASURED, summary.HOT, 0.2),
        ]
        report = self.report(samples)
        self.assertTrue(report["hot"]["ok"])
        self.assertIsNotNone(report["hot"]["latency"])
        self.assertFalse(report["spread"]["ok"])
        self.assertIsNone(report["spread"]["latency"])
        self.assertEqual(report["spread"]["throughput"], 0.0)
        self.assertFalse(report["ok"])

    def test_undeclared_series_do_not_fail_the_run(self):
        samples = [
            sample(summary.SETUP, summary.HOT, 0.5),
            sample(summary.MEASURED, summary.ALL, 0.1),
            sample(summary.MEASURED, summary.HOT, 0.2),
        ]
        report = self.report(samples, series=("all",), scenario="independent")
        self.assertTrue(report["ok"])
        self.assertEqual(report["scenario"], "independent")
        self.assertEqual(report["all"]["successes"], 1)
        self.assertNotIn("hot", report)
        self.assertNotIn("spread", report)

    def test_error_ceiling_fails_the_run_using_only_measured_errors(self):
        samples = [
            sample(summary.SETUP, summary.HOT, 0.01, summary.HTTP_ERROR),
            sample(summary.MEASURED, summary.HOT, 0.10, summary.HTTP_ERROR),
            sample(summary.MEASURED, summary.HOT, 0.11, summary.TIMEOUT),
            sample(summary.MEASURED, summary.SPREAD, 0.12),
        ]
        report = self.report(samples, max_error_rate_percent=1)
        self.assertFalse(report["hot"]["ok"])
        self.assertEqual(report["hot"]["error_rate"], 1.0)
        self.assertTrue(report["spread"]["ok"])
        self.assertFalse(report["ok"])
        failed = summary.invalidate_report(report)
        self.assertFalse(failed["ok"])
        self.assertFalse(failed["hot"]["ok"])
        self.assertFalse(failed["spread"]["ok"])

    def test_nearest_rank_uses_ascending_successful_measured_latencies(self):
        values = [0.01, 0.02, 0.03, 0.04, 0.05, 0.06, 0.07, 0.08, 0.09, 0.10]
        samples = [
            sample(summary.MEASURED, summary.HOT, latency) for latency in values
        ] + [
            sample(summary.MEASURED, summary.SPREAD, 0.5),
            sample(summary.MEASURED, summary.HOT, 99.0, summary.TIMEOUT),
        ]
        report = self.report(samples)
        self.assertEqual(report["hot"]["latency"]["p50"], 0.05)
        self.assertEqual(report["hot"]["latency"]["p95"], 0.10)
        self.assertEqual(report["hot"]["latency"]["p99"], 0.10)
        self.assertEqual(summary.nearest_rank(values, 50), 0.05)
        self.assertEqual(math.ceil(95 / 100 * 10), 10)


class RedactionTests(unittest.TestCase):
    def test_serialized_report_contains_identity_and_omits_credentials(self):
        report = summary.summarize(
            [
                sample(summary.MEASURED, summary.HOT, 0.1),
                sample(summary.MEASURED, summary.SPREAD, 0.2),
            ],
            launcher="compose",
            revision="def5678",
            dirty=True,
            parameters=parameters(),
        )
        report["password"] = PASSWORD
        report["cookie"] = COOKIE
        report["access_token"] = ACCESS_TOKEN
        report["attestation"] = ATTESTATION
        report["invitation_token"] = INVITATION
        report["nested"] = {"refresh_cookie": COOKIE, "bearer": ACCESS_TOKEN}
        text = summary.report_json(report)
        parsed = json.loads(text)
        self.assertEqual(parsed["launcher"], "compose")
        self.assertEqual(parsed["scenario"], "hot-spread")
        self.assertEqual(parsed["revision"], "def5678")
        self.assertTrue(parsed["dirty"])
        self.assertIn("parameters", parsed)
        self.assertIn("hot", parsed)
        self.assertIn("spread", parsed)
        for secret in (PASSWORD, COOKIE, ACCESS_TOKEN, ATTESTATION, INVITATION):
            self.assertNotIn(secret, text)
        self.assertEqual(parsed["password"], "[redacted]")
        self.assertEqual(parsed["access_token"], "[redacted]")
        self.assertEqual(parsed["attestation"], "[redacted]")
        self.assertEqual(parsed["invitation_token"], "[redacted]")


if __name__ == "__main__":
    unittest.main()
