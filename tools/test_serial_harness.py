import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import serial_harness as sh


class SerialHarnessTest(unittest.TestCase):
    def test_dry_run_is_default_and_safe(self):
        rc = sh.main([])
        self.assertEqual(rc, 0)

    def test_validates_action_and_duration_bounds(self):
        self.assertEqual(sh.format_uart_command("NOD,600"), b"NOD,600\n")
        self.assertEqual(sh.format_uart_command("STOP,0"), b"STOP,0\n")
        with self.assertRaises(ValueError):
            sh.format_uart_command("FORWARD,1500")
        with self.assertRaises(ValueError):
            sh.format_uart_command("FLY,500")
        with self.assertRaises(ValueError):
            sh.format_uart_command("NOD,500,EXTRA")

    def test_mock_sim_session_flow(self):
        out = sh.run_session(sh.DEFAULT_BENCH_SEQUENCE, mode="mock-sim")
        flat_replies = [r for _, replies in out for r in replies]
        self.assertIn("PONG", flat_replies)
        self.assertIn("ARMED", flat_replies)
        self.assertIn("ACK,NOD", flat_replies)
        self.assertIn("DONE,NOD,TIME_ELAPSED", flat_replies)
        self.assertIn("ACK,STOP", flat_replies)
        self.assertIn("DISARMED", flat_replies)


if __name__ == "__main__":
    unittest.main()
