import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import cv2
import numpy as np

from ci_watermark import decode, detect


# Shared with CiWatermarkTest.matchesDecoderFixture.
WORD = 0x4BA01FA2


def badge(dark, word):
    foreground, background, wall = (204, 60, 29) if dark else (51, 230, 250)
    image = np.full((112, 224), wall, dtype=np.uint8)
    cv2.circle(image, (78, 56), 27, foreground, -1)
    cv2.circle(image, (78, 56), 22, background, -1)
    if word is not None:
        for i in range(31):
            start = 360 * i / 31 - 90
            ink = foreground + (12 if word & (1 << i) else -12)
            cv2.ellipse(image, (78, 56), (25, 25), 0, start, start + 360 / 31, ink, 2)
    return image


class WatermarkTest(unittest.TestCase):
    def test_both_themes_after_jpeg(self):
        for dark in (True, False):
            encoded = cv2.imencode('.jpg', badge(dark, WORD), [cv2.IMWRITE_JPEG_QUALITY, 85])[1]
            self.assertEqual(detect(cv2.imdecode(encoded, 0))[0], 3083)

    def test_only_five_bright_sectors(self):
        self.assertEqual(detect(badge(True, 0x401C1000)), (7027, 0))

    def test_compressed_pixel_badge_does_not_report_2124(self):
        # Pixel 9a, version 3084, 750x190 title resized to 428x108 then JPEG Q30.
        path = Path(__file__).parent / 'fixtures' / '3084-q30.png'
        gray = cv2.imread(str(path), cv2.IMREAD_GRAYSCALE)
        self.assertIsNone(detect(gray))

    def test_oversized_image_does_not_abort_batch(self):
        with tempfile.TemporaryDirectory() as directory:
            small = Path(directory) / 'badge.png'
            large = Path(directory) / 'large.png'
            self.assertTrue(cv2.imwrite(str(small), badge(False, WORD)))
            self.assertTrue(cv2.imwrite(str(large), np.zeros((200, 200), np.uint8)))
            script = Path(__file__).with_name('ci_watermark.py')
            run = subprocess.run(
                [sys.executable, str(script), str(large), str(small)],
                env=dict(os.environ, OPENCV_IO_MAX_IMAGE_PIXELS='30000'),
                capture_output=True, text=True, check=False
            )
            self.assertEqual(run.returncode, 1)
            self.assertEqual(run.stdout.splitlines(), [
                f'{large}: unknown', f'{small}: versionCode=3083 corrected=0'
            ], run.stderr)

    def test_three_weak_errors(self):
        signal = np.array([12 if WORD & (1 << i) else -12 for i in range(31)])
        signal[[0, 5, 24]] //= -4
        self.assertEqual(decode(signal), (3083, 3))

    def test_unmarked_and_conflicting_badges(self):
        self.assertIsNone(detect(badge(True, None)))
        self.assertIsNone(detect(np.hstack([badge(False, WORD), badge(True, WORD ^ 0x8FAF)])))


if __name__ == '__main__':
    unittest.main()
