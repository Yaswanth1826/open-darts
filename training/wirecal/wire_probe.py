import json
import sys

import cv2
import numpy as np

from . import wire_geom as G
from . import wire_measure as M

path = sys.argv[1]
out = sys.argv[2]
lab = json.load(open(path[:-4] + ".labels.json"))
img = cv2.imread(path)
H0 = G.board_to_image(lab["corners"])
lm = M.detect(img, H0)
print(len(lm), "landmarks:", sum(l["kind"] == "ring" for l in lm), "ring,", sum(l["kind"] == "wire" for l in lm), "wire")
big = cv2.resize(img, None, fx=2, fy=2, interpolation=cv2.INTER_CUBIC)
for l in lm:
    c = (0, 255, 0) if l["kind"] == "ring" else (255, 0, 255)
    cv2.circle(big, (int(round(l["p"][0] * 2)), int(round(l["p"][1] * 2))), 2, c, -1)
for R in G.APP_RINGS:
    pts = G.apply(H0, np.array([G.polar(R, a) for a in np.arange(0, 360, 2)]))
    cv2.polylines(big, [np.round(pts * 2).astype(np.int32)], True, (0, 255, 255), 1, cv2.LINE_AA)
cv2.imwrite(out, big)
