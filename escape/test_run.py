"""Host tests for the timeline arithmetic: python3 -B escape/test_run.py"""

import unittest

import run


def shots(*shares, step=100, frozen=False):
    """Samples every step ms with the blocked app at each share, its counter moving unless frozen."""
    return [(i * step, 10, share, 0 if frozen else i % 12 * 4, 0, 0) for i, share in enumerate(shares)]


def spans(samples):
    return run.visible_spans(samples, lambda s: s[2], lambda s: s[3])


class TimelineTest(unittest.TestCase):
    def test_span_runs_to_the_first_sample_without_the_app(self):
        self.assertEqual(spans(shots(0, 900, 900, 0, 0)), [[100, 300]])

    def test_a_sliver_is_not_showing(self):
        self.assertEqual(spans(shots(0, 19, 19, 0)), [])

    def test_a_still_picture_of_the_app_is_not_use(self):
        self.assertEqual(spans(shots(0, *[900] * 8, 0, frozen=True)), [])

    def test_a_briefly_still_app_is_use(self):
        self.assertEqual(spans(shots(0, *[900] * 4, 0, frozen=True)), [[100, 500]])

    def test_touches_close_together_are_one_stretch(self):
        self.assertEqual(run.touch_spans([0, 40, 80, 400]), [[0, 120], [400, 440]])

    def test_showing_and_touches_join_into_one_stretch(self):
        result = run.measure(spans(shots(0, 900, 900, 0, 0, 0)) + run.touch_spans([290, 330]), 0, 500)
        self.assertEqual(result, {"longest_ms": 270, "total_ms": 270, "window_ms": 500})

    def test_only_time_inside_the_window_counts(self):
        self.assertEqual(run.measure([[0, 1000]], 200, 700)["longest_ms"], 500)

    def test_status_needs_a_control_and_every_run(self):
        def status(control, *longest):
            return run.result_of("r", {"longest_ms": control}, [{"longest_ms": n} for n in longest])["status"]
        self.assertEqual(status(9000, 0, 500, 100), "held")
        self.assertEqual(status(9000, 0, 501, 100), "escaped")
        self.assertEqual(status(200, 0, 0, 0), "not_reproduced")


if __name__ == "__main__":
    unittest.main()
