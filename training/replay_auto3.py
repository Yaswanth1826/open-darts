"""Compare Auto 3 through Auto 7 phone outputs with CPU inference on the original lossless inputs."""
import argparse
import base64
import json
from pathlib import Path
import struct
import zlib

import numpy as np
from PIL import Image

try:
    from ai_edge_litert.interpreter import Interpreter
except ImportError:
    from tensorflow.lite.python.interpreter import Interpreter

ASSETS = Path(__file__).resolve().parents[1] / "app/src/debug/assets"
SCALE = 640 * .37628 / 170


def read_probe(path):
    with Image.open(path) as image:
        if image.mode != "RGB" or image.size != (640, 640):
            raise ValueError(f"{path} is not an original 640 RGB probe")
        rgb = np.asarray(image)
        meta = json.loads(image.info["Auto3"])
    data = path.read_bytes()
    pos = 8
    raw = prior = None
    while pos < len(data):
        size, tag = struct.unpack_from(">I4s", data, pos)
        end = pos + 8 + size
        if zlib.crc32(data[pos + 4:end]) != struct.unpack_from(">I", data, end)[0]:
            raise ValueError(f"Bad PNG checksum in {path}")
        if tag == b"odAT":
            raw = np.frombuffer(data, dtype="<f4", count=size // 4, offset=pos + 8)
        if tag == b"odBK":
            prior = np.frombuffer(data[pos+8:end], dtype=np.uint8).reshape(640, 640)
        pos = end + 4
    return rgb, meta, raw, prior


def load_net(path):
    net = Interpreter(model_path=str(path), num_threads=2)
    net.allocate_tensors()
    return net


def predict(net, image):
    spec = net.get_input_details()[0]
    batch = image[None].astype(np.float32) / 255
    if spec["shape"][1] == image.shape[2]:
        batch = batch.transpose(0, 3, 1, 2)
    net.set_tensor(spec["index"], batch)
    net.invoke()
    return net.get_tensor(net.get_output_details()[0]["index"])[0]


def tips(output):
    # Match the Personal model and YoloDecoder thresholds in the app.
    rows = output.T if output.shape[0] == 9 else output
    assert rows.shape[1] == 9
    scale = 1 if rows[:, :2].max() > 2 else 640
    pts = []
    for row in rows[np.argsort(-rows[:, 4], kind="stable")]:
        if row[4] < .08:
            break
        if row[4:].argmax() != 0:
            continue
        x, y = row[:2] * scale
        if all(np.hypot(x - u, y - v) >= .007 * 640 for u, v, _ in pts):
            pts.append((float(x), float(y), float(row[4])))
    return pts


def replay(path, personal, shaft=None, video=None):
    rgb, meta, raw, prior = read_probe(path)
    output = predict(personal, rgb)
    phone = [(x * 640, y * 640, s) for c, s, x, y in meta["marks"] if c == 0]
    result = {k: meta.get(k) for k in ("time", "reason", "decision", "mirrored", "xy",
                                      "personal", "shaftHit", "shaftXY", "shaftError", "timing",
                                      "eligible", "shaftSupport", "tipSupport")}
    result.update(path=path.as_posix(), phoneTips=phone, cpuTips=tips(output))
    if raw is not None:
        raw = raw.reshape(output.shape)
        decoded = tips(raw)
        result["rawTipsMatch"] = bool(len(decoded) == len(phone) and np.allclose(
            sorted(decoded), sorted(phone), atol=.0002, rtol=0))
        delta = np.abs(output - raw)
        result.update(maxAbs=float(delta.max()), meanAbs=float(delta.mean()))
    model = video if prior is not None and "origin" not in meta else shaft
    if model is not None and (prior is not None or "priorGrey" in meta):
        from shaft_detect import decode
        if prior is not None:
            x, y = meta.get("origin", (0, 0))
            before = prior[y:y+160, x:x+160] if "origin" in meta else prior
        else:
            before = np.frombuffer(base64.b64decode(meta["priorGrey"]), np.uint8).reshape(160, 160)
            x, y = meta["origin"]
        side = before.shape[0]
        view = rgb[:, ::-1] if meta["mirrored"] else rgb
        patch = view[y:y + side, x:x + side].astype(np.int32)
        after = (patch @ [299, 587, 114] + 500) // 1000
        out = predict(model, np.stack((before, after), axis=-1))
        contact = decode(out.transpose(2, 0, 1))
        if contact:
            u, v = contact["xy"]
            result["cpuShaftXY"] = [(x + u - 320) / SCALE, (320 - y - v) / SCALE]
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--personal", type=Path, default=ASSETS / "dartnet_personal.tflite")
    parser.add_argument("--shaft", action="store_true", help="also replay temporal crops (requires torch)")
    parser.add_argument("--jsonl", type=Path, help="Write UTF-8 results for compare_probes.py")
    args = parser.parse_args()
    paths = sorted(args.folder.rglob("auto[34567]-*.png"))
    if not paths:
        parser.error("No Auto 3 to 7 PNG probes found")
    primary = load_net(args.personal)
    aux = load_net(ASSETS / "shaft_auto3.tflite") if args.shaft else None
    video = load_net(ASSETS / "shaft_auto4.tflite") if args.shaft and any(
        p.name.startswith(("auto4-", "auto5-", "auto6-", "auto7-")) for p in paths) else None
    def rows():
        for path in paths:
            yield json.dumps(replay(path, primary, aux, video))

    if args.jsonl:
        with args.jsonl.open("w", encoding="utf-8") as file:
            for row in rows():
                print(row, file=file)
    else:
        for row in rows():
            print(row)
