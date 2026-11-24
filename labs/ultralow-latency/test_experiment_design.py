import unittest
from experiment_design import balanced_plan, design_summary


class CrossoverTest(unittest.TestCase):
    def test_complete_cycles_balance_positions_and_preceding_treatments(self):
        for n in (1, 2, 3, 4, 5, 6, 7):
            modes = [str(i) for i in range(n)]
            blocks = n * (2 if n > 1 and n % 2 else 1)
            plan = balanced_plan(modes, blocks, 17)
            with self.subTest(n=n):
                self.assertEqual(len(plan), n * blocks)
                summary = design_summary(plan)
                self.assertTrue(summary['positions_balanced'])
                self.assertTrue(summary['within_block_carryover_balanced'])
                for block in range(1, blocks + 1):
                    self.assertEqual(sorted(row['mode'] for row in plan if row['block'] == block), modes)

    def test_incomplete_cycle_is_visible_and_seed_is_reproducible(self):
        modes = ['control', 'sdk', 'ebpf']
        plan = balanced_plan(modes, 2, 99)
        self.assertEqual(plan, balanced_plan(modes, 2, 99))
        self.assertFalse(design_summary(plan)['positions_balanced'])
        full = balanced_plan(modes, 6, 99)
        orders = {tuple(row['mode'] for row in full if row['block'] == b) for b in range(1, 7)}
        self.assertEqual(len(orders), 6)


if __name__ == '__main__':
    unittest.main()
