"""Difficulty buckets for the whole-board section model, from the dart tips of one photo (board mm).

empty         no dart on the board (phantom-dart test)
one           one dart
multi_apart   2+ darts in different sections, nearest two tips >= CLOSE_MM apart
multi_close   2+ darts in different sections, nearest two tips < CLOSE_MM apart (neighbouring sections / wire straddlers)
same_section  2+ darts in one section (stacked or grouped)
"""
import numpy as np

import board_labels as bl
import dart_data
import sections

CLOSE_MM = 15.0
BUCKETS = ("empty", "one", "multi_apart", "multi_close", "same_section")


def bucket_of_tips(tips_mm):
    tips = [p for p in np.asarray(tips_mm, float).reshape(-1, 2) if sections.class_of_mm(*p) != 0]
    if not tips:
        return "empty"
    if len(tips) == 1:
        return "one"
    classes = [int(sections.class_of_mm(*p)) for p in tips]
    if len(set(classes)) < len(classes):
        return "same_section"
    nearest = min(np.hypot(*(np.subtract(a, b))) for i, a in enumerate(tips) for b in tips[i + 1:])
    return "multi_close" if nearest < CLOSE_MM else "multi_apart"


def item_bucket(item):
    """Bucket of a manifest item ({photo, corners, darts?}); items without darts use the label pack."""
    darts = np.float64(item["darts"] if "darts" in item else dart_data.darts_for(item["photo"])).reshape(-1, 2)
    if not len(darts):
        return "empty"
    to_mm = bl.photo_to_mm_matrix(np.float32(item["corners"])).astype(np.float64)
    return bucket_of_tips(bl.apply(to_mm, darts)[0])
