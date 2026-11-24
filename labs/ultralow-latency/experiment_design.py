"""Predeclare treatment order; balance position and first-order carryover per complete cycle."""
import collections
import random

PROTOCOL = 'external-http-v2'
PRIMARY_MODES = ('control', 'ebpf', 'sdk')


def balanced_plan(modes, repetitions, seed):
    if not modes or len(set(modes)) != len(modes) or repetitions < 1:
        raise ValueError('Distinct modes and at least one block are required')
    rng = random.Random(seed)
    n = len(modes)
    plan = []
    while len(plan) < repetitions * n:
        labels = list(modes)
        rng.shuffle(labels)
        # Williams design: 0, 1, n-1, 2, n-2, ...; odd n needs the reverse rows.
        row = [0]
        low, high = 1, n - 1
        while low <= high:
            row.append(low)
            low += 1
            if low <= high:
                row.append(high)
                high -= 1
        rows = [[labels[(index + shift) % n] for index in row] for shift in range(n)]
        rng.shuffle(rows)
        if n > 1 and n % 2:
            reverse = [list(reversed(item)) for item in rows]
            rng.shuffle(reverse)
            rows += reverse
        for order in rows:
            block = len(plan) // n + 1
            if block > repetitions:
                break
            plan.extend({'block': block, 'position': position, 'mode': mode}
                        for position, mode in enumerate(order, 1))
    return plan


def design_summary(plan):
    modes = list(dict.fromkeys(row['mode'] for row in plan))
    counts = {mode: [sum(row['mode'] == mode and row['position'] == position for row in plan)
                     for position in range(1, len(modes) + 1)] for mode in modes}
    blocks = collections.defaultdict(list)
    for row in plan:
        blocks[row['block']].append(row['mode'])
    preceding = collections.Counter((a, b) for order in blocks.values() for a, b in zip(order, order[1:]))
    transition_counts = [preceding[a, b] for a in modes for b in modes if a != b]
    return {'method': 'Williams crossover; randomized labels and row order',
            'position_counts': counts,
            'positions_balanced': all(len(set(value)) == 1 for value in counts.values()),
            'within_block_carryover_balanced': len(set(transition_counts)) <= 1,
            'complete_cycle_blocks': len(modes) * (2 if len(modes) > 1 and len(modes) % 2 else 1),
            'note': 'Balance is not a power calculation or proof of stationarity; block boundaries are not balanced.'}
