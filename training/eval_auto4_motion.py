"""Apply a known gradual swing to phone photos and test the Android Kotlin aligner.

Only the original recorded corners are supplied. Errors describe change relative
to that starting fit. No independent calibration truth or real video is implied.
"""
import argparse
from pathlib import Path
import subprocess
import struct

from replay_auto3 import load_net

import cv2
import numpy as np

from from_captures import load_meta


def replay(folder, java, classpath):
    runner = Path(__file__).with_name("Auto4Replay.java")
    with subprocess.Popen([java, "-cp", classpath, str(runner), "--motion"],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc:
        def track(image, initial=None):
            proc.stdin.write(bytes([int(initial is not None)]))
            proc.stdin.write(cv2.resize(image, (480, 360), interpolation=cv2.INTER_AREA).tobytes())
            if initial is not None:
                proc.stdin.write(initial.astype(">f8").tobytes())
            proc.stdin.flush()
            line = proc.stdout.readline()
            if not line:
                raise RuntimeError("JVM stopped")
            return np.fromstring(line.decode().strip(), sep=" ").reshape(-1, 2)

        net = load_net(Path(__file__).resolve().parents[1] / "app/src/main/assets/boardnet.tflite")
        spec = net.get_input_details()[0]
        side = spec["shape"][1]

        def localize(rgb):
            proc.stdin.write(struct.pack(">Bi", 2, side))
            proc.stdin.write(rgb.tobytes())
            proc.stdin.flush()
            pixels = np.frombuffer(proc.stdout.read(int(side*side*3*4)), "<f4")
            net.set_tensor(spec["index"], pixels.reshape(spec["shape"]))
            net.invoke()
            out = net.get_tensor(net.get_output_details()[0]["index"])
            proc.stdin.write(out.astype("<f4").tobytes())
            proc.stdin.flush()
            return np.fromstring(proc.stdout.readline().decode().strip(), sep=" ").reshape(-1, 2)

        fallback = []
        errors = []
        abrupt = []
        covered = 0
        count = 0
        for path in sorted(folder.rglob("*.jpg"))[::8]:
            meta = load_meta(path)
            if not meta or len(meta["corners"]) != 4:
                continue
            image = cv2.imread(str(path), 0)
            h, w = image.shape
            corners = np.float64(meta["corners"]) * [960/w, 720/h]
            image = cv2.resize(image, (960, 720))
            count += 1
            rgb = cv2.resize(cv2.cvtColor(cv2.imread(str(path)), cv2.COLOR_BGR2RGB), (960, 720))
            track(image, corners)
            for i, j in enumerate([1, 2, 3, 4, 5, 4, 3, 2, 1, 0, 5]):
                transform = cv2.getRotationMatrix2D((480, 360), j*2, 1-j*.01)
                transform[:, 2] += [j*13, -j*4]
                pose = track(cv2.warpAffine(image, transform, (960, 720)))
                if pose.size:
                    target = corners @ transform[:, :2].T + transform[:, 2]
                    (errors if i < 10 else abrupt).append(np.linalg.norm(pose-target, axis=1).max())
                elif i == 10:
                    restored = localize(cv2.warpAffine(rgb, transform, (960, 720)))
                    if restored.size:
                        target = corners @ transform[:, :2].T + transform[:, 2]
                        fallback.append(np.linalg.norm(restored-target, axis=1).max())
            blocked = image.copy()
            blocked[:, 320:700] = 128
            covered += int(track(blocked).size == 0)
        proc.stdin.close()
        if proc.wait() or not count:
            raise RuntimeError("JVM failed or no labelled photos")
        for label, series, total in [("gradual", errors, count*10), ("abrupt", abrupt, count)]:
            print(label, "tracked", len(series), "/", total, "max corner error px", max(series, default=None))
        print("BoardNet reacquired", len(fallback), "/", count - len(abrupt),
              "median and P90 max corner difference px", np.percentile(fallback, [50, 90]) if fallback else None)
        print("blocked rejected", covered, "/", count)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--java", default="java")
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    replay(args.folder, args.java, args.classpath)
