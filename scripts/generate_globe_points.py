"""Generate a compact land-dot atlas from Natural Earth 1:110m public-domain data.

Input: https://github.com/nvkelso/natural-earth-vector/blob/master/geojson/ne_110m_land.geojson
The generated coordinates are deliberately sparse so Android can animate them cheaply.
"""

import json
import math
from pathlib import Path


def contains(ring, longitude, latitude):
    inside = False
    previous = ring[-1]
    for current in ring:
        x1, y1 = previous
        x2, y2 = current
        if (y1 > latitude) != (y2 > latitude):
            x_hit = (x2 - x1) * (latitude - y1) / (y2 - y1) + x1
            if longitude < x_hit:
                inside = not inside
        previous = current
    return inside


source = Path("/tmp/iproxy_ne_land.geojson")
features = json.loads(source.read_text())["features"]
polygons = []
for feature in features:
    geometry = feature["geometry"]
    coordinates = geometry["coordinates"]
    groups = [coordinates] if geometry["type"] == "Polygon" else coordinates
    for group in groups:
        outer = group[0]
        xs = [point[0] for point in outer]
        ys = [point[1] for point in outer]
        polygons.append((min(xs), max(xs), min(ys), max(ys), outer))

output = Path("app/src/main/assets/globe_land_points.csv")
with output.open("w") as out:
    for latitude in range(-78, 82, 4):
        shift = 2 if (latitude // 4) % 2 else 0
        for longitude in range(-180 + shift, 180, 4):
            if any(
                west <= longitude <= east and south <= latitude <= north
                and contains(ring, longitude, latitude)
                for west, east, south, north, ring in polygons
            ):
                out.write(f"{latitude},{longitude}\n")
print(f"Generated {sum(1 for _ in output.open())} land points")
