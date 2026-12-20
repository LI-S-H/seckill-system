import unittest
from baseline import verify


class ResultTest(unittest.TestCase):
    def test_repeat(self):
        verify(["1:37"] * 3, 3, True, 2, 1, {"1": "37"}, {"1:37"})

    def test_limited(self):
        verify(["1:37", "2:sold"], 2, False, 1, 0, {"1": "37"}, {"1:37"})

    def test_inconsistent(self):
        for bad in (["1:37", "2:37"], ["1:37"], ["1:37", "error"], ["2:37", "1:sold"]):
            with self.assertRaises(ValueError):
                verify(bad, 2, False, 1, 0, {"1": "37"}, {"1:37"})
        for stock, pending in [(1, {"1:37"}), (0, set())]:
            with self.assertRaises(ValueError):
                verify(["1:37"], 1, False, 1, stock, {"1": "37"}, pending)


if __name__ == "__main__":
    unittest.main()
