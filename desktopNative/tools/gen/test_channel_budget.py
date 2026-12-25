"""The desktop bridge uses a 32-bit notification mask; channel IDs must never alias."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import gen


class ChannelBudgetTest(unittest.TestCase):
    def parse(self, ids):
        with tempfile.TemporaryDirectory() as folder:
            dto = Path(folder) / "dto"
            dto.mkdir()
            (dto / "Channels.kt").write_text(
                "\n".join(
                    f'val C{i} = ChannelSpec({channel}, "channel{i}", ChannelKind.STRINGS, "")'
                    for i, channel in enumerate(ids)
                ), encoding="utf-8"
            )
            with patch.object(gen, "CORE_SRC_DIRS", [folder]):
                return gen.parse_dtos()[2]

    def test_real_protocol_fills_but_does_not_exceed_mask(self):
        channels = gen.parse_dtos()[2]
        self.assertEqual([c["id"] for c in channels], list(range(32)))
        generated = json.loads((Path(__file__).resolve().parents[2] / "ui" / "generated" / "protocol.json").read_text(encoding="utf-8"))
        self.assertEqual(channels, generated["channels"])

    def test_accepts_last_bit(self):
        self.assertEqual(self.parse(range(32))[-1]["id"], 31)

    def test_rejects_33rd_channel(self):
        with self.assertRaisesRegex(SystemExit, "32-bit"):
            self.parse(range(33))

    def test_rejects_out_of_range_even_with_fewer_channels(self):
        with self.assertRaisesRegex(SystemExit, "32-bit"):
            self.parse([0, 32])

    def test_rejects_negative_id(self):
        with self.assertRaisesRegex(SystemExit, "32-bit"):
            self.parse([-1, 0])

    def test_rejects_duplicate_id(self):
        with self.assertRaisesRegex(SystemExit, "duplicate"):
            self.parse([0, 0])


if __name__ == "__main__":
    unittest.main()