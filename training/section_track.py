"""Two-frame confirmation for SectionNet detections: a dart only counts once it shows up in consecutive looks.

One look of SectionNet gives phantoms on about 1 in 10 empty pairs and misses a few darts. A phantom is rarely at the same
place in two looks; a real dart is. Votes are kept per place, so a miss in one look does not lose a dart that was confirmed.
Positions are in output cells (see section_model.decode); mm_per_cell converts the match radius.
"""
import math


class Confirmer:
    def __init__(self, mm_per_cell, match_mm=6.0, need=2, forget=3):
        self.radius = match_mm / mm_per_cell
        self.need, self.forget = need, forget
        self.tracks = []  # dicts: x, y, hits, missed, reads, confirmed

    def update(self, peaks):
        """peaks: (x, y, strength, ring, sector) from one look. Returns the confirmed darts as (x, y, ring, sector)."""
        taken = set()
        for track in self.tracks:
            best, best_d = None, self.radius
            for i, p in enumerate(peaks):
                d = math.hypot(p[0] - track["x"], p[1] - track["y"])
                if i not in taken and d <= best_d:
                    best, best_d = i, d
            if best is None:
                track["missed"] += 1
                continue
            taken.add(best)
            x, y, _, ring, sector = peaks[best]
            track.update(x=x, y=y, hits=track["hits"] + 1, missed=0)
            track["reads"].append((ring, sector))
        for i, (x, y, _, ring, sector) in enumerate(peaks):
            if i not in taken:
                self.tracks.append({"x": x, "y": y, "hits": 1, "missed": 0, "reads": [(ring, sector)]})
        self.tracks = [t for t in self.tracks if t["missed"] < self.forget or t["hits"] >= self.need]
        return [(t["x"], t["y"], *max(set(t["reads"]), key=t["reads"].count))
                for t in self.tracks if t["hits"] >= self.need]


def confirm(looks, mm_per_cell, **options):
    """Confirmed darts after feeding a sequence of looks, e.g. confirm([peaks_1, peaks_2], 2.4)."""
    tracker = Confirmer(mm_per_cell, **options)
    result = []
    for peaks in looks:
        result = tracker.update(peaks)
    return result
