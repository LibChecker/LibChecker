# /// script
# requires-python = ">=3.10"
# dependencies = ["numpy>=1.24", "opencv-python-headless>=4.8"]
# ///
"""Read LibChecker's Debug versionCode from a screenshot, entirely offline."""

import argparse
from itertools import combinations
from pathlib import Path

import cv2
import numpy as np


def syndrome(word):
    while word.bit_length() > 15:
        word ^= 0x8FAF << (word.bit_length() - 16)
    return word


# All error patterns within the BCH(31, 16, 7) correction radius.
ERRORS = {}
for count in range(4):
    for positions in combinations(range(31), count):
        pattern = sum(1 << i for i in positions)
        ERRORS[syndrome(pattern)] = pattern


def decode(signal):
    raw = sum(1 << i for i in range(31) if signal[i] > 0) ^ 0x4DA59CD3
    error = ERRORS.get(syndrome(raw))
    if error is None:
        return None
    word = raw ^ error
    signs = 2 * (((word ^ 0x4DA59CD3) >> np.arange(31)) & 1) - 1
    amplitude = signal @ signs / 31
    # Reject faint, unrelated or severely damaged rings even if BCH found a word.
    if not 4 <= amplitude <= 16 or amplitude < 0.80 * np.sqrt(np.mean(signal**2)):
        return None
    # Reject corrections that would flip strongly marked sectors.
    if np.sum(np.maximum(-signal * signs, 0)) > 1.5 * amplitude:
        return None
    return word >> 15, error.bit_count()


def read_ring(gray, x, y, diameter):
    # Sector zero starts at twelve o'clock. Sample away from both radial edges.
    angles = (np.arange(31)[:, None] + np.linspace(0.18, 0.82, 7)) * (2 * np.pi / 31)
    radius = diameter * np.linspace(0.44, 0.475, 5)[:, None, None]
    map_x = (x + radius * np.sin(angles)).reshape(5, -1).astype(np.float32)
    map_y = (y - radius * np.cos(angles)).reshape(5, -1).astype(np.float32)
    ring = cv2.remap(gray, map_x, map_y, cv2.INTER_CUBIC)
    center = gray[round(y - diameter * 0.36), round(x)]
    baseline = 204 if ring.mean() > 128 else 51
    if abs(float(center) - baseline) < 90 or abs(ring.mean() - baseline) > 20:
        return None
    # Resampling bleeds background into the ring. Estimate the midpoint
    # between both brightness levels without letting edge spikes dominate.
    levels = ring.reshape(5, 31, 7).mean(axis=(0, 2))
    # The mask guarantees at least five sectors of each polarity.
    low, high = np.sort(levels)[[4, -5]]
    midpoint = (low + high) / 2
    if abs(midpoint - baseline) > 15 or not 11 <= high - low <= 34:
        return None
    result = decode(np.clip(levels - midpoint, -18, 18))
    # Below 30 px each sector spans less than three pixels. Compression
    # can push a damaged ring into a different codeword's correction radius.
    if diameter < 30 and result is not None and result[1] != 0:
        return None
    return result


def locate(gray):
    for mode in (cv2.THRESH_BINARY, cv2.THRESH_BINARY_INV):
        mask = cv2.threshold(gray, 128, 255, mode)[1]
        contours = cv2.findContours(mask, cv2.RETR_LIST, cv2.CHAIN_APPROX_NONE)[0]
        for contour in contours:
            _, _, w, h = cv2.boundingRect(contour)
            if not 26 <= w <= 180 or abs(w - h) > 1:
                continue
            if abs(cv2.contourArea(contour) / (w * h) - np.pi / 4) > 0.09:
                continue
            (cx, cy), (a, b), _ = cv2.fitEllipse(contour)
            diameter = (a + b) / 2 + 1
            if abs(a - b) > 1.5 or not 26 <= diameter <= 180:
                continue
            margin = diameter * 0.48
            if margin <= cx < gray.shape[1] - margin and margin <= cy < gray.shape[0] - margin:
                yield cx, cy, diameter


def detect(gray):
    matches = {}
    for x, y, diameter in locate(gray):
        result = read_ring(gray, x, y, diameter)
        if result is not None:
            version, corrected = result
            matches[version] = min(corrected, matches.get(version, 4))
    return next(iter(matches.items())) if len(matches) == 1 else None


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('images', nargs='+', type=Path)
    failed = False
    for path in parser.parse_args().images:
        try:
            gray = cv2.imread(str(path), cv2.IMREAD_GRAYSCALE)
            result = detect(gray) if gray is not None else None
        except cv2.error:
            result = None
        if result is None:
            failed = True
            print(f'{path}: unknown')
        else:
            print(f'{path}: versionCode={result[0]} corrected={result[1]}')
    raise SystemExit(int(failed))
