"""Daemon-free named scenario catalog (P91A-T08)."""

import sys
import unittest
from pathlib import Path


BENCH = Path(__file__).resolve().parents[1] / "bench"
if str(BENCH) not in sys.path:
    sys.path.insert(0, str(BENCH))

import scenarios
import summary


CATALOG_NAMES = (
    "hot-spread",
    "independent",
    "multi-hot",
    "read-heavy",
    "write-heavy",
    "large-group",
    "many-small",
)
GROUPS = ["g0", "g1", "g2", "g3"]


class CatalogTests(unittest.TestCase):
    def test_every_named_scenario_resolves(self):
        self.assertEqual(set(scenarios.CATALOG), set(CATALOG_NAMES))
        self.assertEqual(scenarios.DEFAULT, "hot-spread")
        for name in CATALOG_NAMES:
            with self.subTest(name=name):
                module = scenarios.load(name)
                self.assertEqual(module.NAME, name)
                self.assertGreaterEqual(module.SEED_GROUPS, module.MIN_GROUPS)
                self.assertGreaterEqual(module.SEED_USERS, module.MIN_USERS)
                self.assertGreaterEqual(len(module.SERIES), 1)
                self.assertGreaterEqual(len(module.OPERATIONS), 1)

    def test_unknown_name_is_rejected(self):
        with self.assertRaises(scenarios.UnknownScenario):
            scenarios.load("not-a-scenario")
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({"SHAREWISE_BENCH_SCENARIO": "not-a-scenario"})


class AssignmentTests(unittest.TestCase):
    def test_hot_spread_and_multi_hot_pin_hot_workers(self):
        hot_spread = scenarios.load("hot-spread")
        self.assertEqual(hot_spread.assign(0, 0, GROUPS, 4, 1, 2), ("g0", scenarios.HOT))
        self.assertEqual(hot_spread.assign(1, 0, GROUPS, 4, 1, 2), ("g0", scenarios.HOT))
        self.assertEqual(hot_spread.assign(2, 0, GROUPS, 4, 1, 2)[1], scenarios.SPREAD)
        self.assertNotEqual(hot_spread.assign(2, 0, GROUPS, 4, 1, 2)[0], "g0")
        self.assertEqual(hot_spread.assign(0, 0, GROUPS, 1, 1, 2), ("g0", scenarios.HOT))
        self.assertEqual(hot_spread.assign(0, 1, GROUPS, 1, 1, 2)[1], scenarios.SPREAD)

        multi_hot = scenarios.load("multi-hot")
        self.assertEqual(multi_hot.assign(0, 0, GROUPS, 4, 2), ("g0", scenarios.HOT))
        self.assertEqual(multi_hot.assign(1, 0, GROUPS, 4, 2), ("g1", scenarios.HOT))
        self.assertEqual(multi_hot.assign(2, 0, GROUPS, 4, 2)[1], scenarios.SPREAD)
        self.assertIn(multi_hot.assign(2, 0, GROUPS, 4, 2)[0], ("g2", "g3"))

    def test_independent_large_group_and_many_small_round_robin(self):
        for name in ("independent", "large-group", "many-small"):
            module = scenarios.load(name)
            with self.subTest(name=name):
                seen = {
                    module.assign(worker, iteration, GROUPS, 4, 1)[0]
                    for worker in range(4)
                    for iteration in range(8)
                }
                self.assertEqual(seen, set(GROUPS))
                self.assertEqual(module.assign(0, 0, GROUPS, 4, 1)[1], scenarios.ALL)
                self.assertEqual(module.SERIES, (scenarios.ALL,))

    def test_read_heavy_and_write_heavy_keep_hot_spread_assignment(self):
        hot_spread = scenarios.load("hot-spread")
        for name in ("read-heavy", "write-heavy"):
            module = scenarios.load(name)
            with self.subTest(name=name):
                self.assertEqual(module.SERIES, hot_spread.SERIES)
                for worker in range(4):
                    for iteration in range(6):
                        self.assertEqual(
                            module.assign(worker, iteration, GROUPS, 4, 1, 2),
                            hot_spread.assign(worker, iteration, GROUPS, 4, 1, 2),
                        )


class MixAndSeedTests(unittest.TestCase):
    def test_read_heavy_and_write_heavy_operation_lists(self):
        read_heavy = scenarios.load("read-heavy")
        write_heavy = scenarios.load("write-heavy")
        self.assertEqual(
            read_heavy.OPERATIONS,
            (scenarios.EXPENSE, scenarios.SETTLEMENT)
            + (scenarios.BALANCES,) * 4
            + (scenarios.HISTORY,) * 4,
        )
        self.assertEqual(
            write_heavy.OPERATIONS,
            (scenarios.EXPENSE,) * 4 + (scenarios.SETTLEMENT,) * 2 + (scenarios.BALANCES,),
        )
        self.assertEqual(scenarios.load("hot-spread").OPERATIONS, scenarios.MIXED)

    def test_seed_defaults_and_override_floors(self):
        hot_spread = summary.parse_parameters({})
        self.assertEqual(hot_spread["scenario"], "hot-spread")
        self.assertEqual(hot_spread["groups"], 4)
        self.assertEqual(hot_spread["users"], 4)

        large = summary.parse_parameters({"SHAREWISE_BENCH_SCENARIO": "large-group"})
        self.assertEqual(large["groups"], 2)
        self.assertEqual(large["users"], 16)

        many = summary.parse_parameters({"SHAREWISE_BENCH_SCENARIO": "many-small"})
        self.assertEqual(many["groups"], 16)
        self.assertEqual(many["users"], 2)

        independent = summary.parse_parameters({
            "SHAREWISE_BENCH_SCENARIO": "independent",
            "SHAREWISE_BENCH_GROUPS": "1",
        })
        self.assertEqual(independent["groups"], 1)

        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({
                "SHAREWISE_BENCH_SCENARIO": "large-group",
                "SHAREWISE_BENCH_USERS": "4",
            })
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({
                "SHAREWISE_BENCH_SCENARIO": "many-small",
                "SHAREWISE_BENCH_GROUPS": "4",
            })
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({
                "SHAREWISE_BENCH_SCENARIO": "multi-hot",
                "SHAREWISE_BENCH_GROUPS": "4",
                "SHAREWISE_BENCH_HOT_GROUPS": "4",
            })
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({
                "SHAREWISE_BENCH_SCENARIO": "multi-hot",
                "SHAREWISE_BENCH_GROUPS": "4",
                "SHAREWISE_BENCH_HOT_GROUPS": "2",
                "SHAREWISE_BENCH_CONCURRENCY": "2",
            })
        with self.assertRaises(summary.ParameterError):
            summary.parse_parameters({
                "SHAREWISE_BENCH_SCENARIO": "hot-spread",
                "SHAREWISE_BENCH_CONCURRENCY": "2",
            })


if __name__ == "__main__":
    unittest.main()
