"""How much does input resolution matter? Runs eval_phone_labels on photos degraded by a factor (down, then back up).

    python eval_resolution_sensitivity.py 1.0 0.75 0.5 0.35 -- dart.pt photos labels.json tip.pt [--val 25]
Factor 1.0 is the stored photo (960x720). A steep rise in tip error going from 1.0 to 0.5 predicts a gain from sources above
960x720; a flat curve means the limit is elsewhere (labels, calibration, model). Experimental, touches no shipped code.
"""
import sys

import cv2

import eval_phone_labels as ev

_imread = cv2.imread


def main():
    i = sys.argv.index("--")
    factors = [float(f) for f in sys.argv[1:i]]
    rest = sys.argv[i + 1:]
    for f in factors:
        def degraded(path, *a, _f=f):
            img = _imread(path, *a)
            if img is None or _f >= 1:
                return img
            h, w = img.shape[:2]
            small = cv2.resize(img, (round(w * _f), round(h * _f)), interpolation=cv2.INTER_AREA)
            return cv2.resize(small, (w, h), interpolation=cv2.INTER_LINEAR)
        cv2.imread = degraded
        sys.argv = ["eval_phone_labels.py"] + rest
        print(f"--- factor {f}")
        ev.main()


if __name__ == "__main__":
    main()
