#!/usr/bin/env python3
"""
Extracts a compact undirected road routing graph from app/src/main/assets/cairo_giza.mbtiles
(Shortbread vector tile schema, 'streets' layer) into app/src/main/assets/cairo_roads_graph.json
for pure-Kotlin offline A* road-following navigation inside MojassamLauncher.
"""
import gzip
import json
import math
import os
import sqlite3
import sys

try:
    import mapbox_vector_tile
except ImportError:
    print("WARN: mapbox-vector-tile not installed; skipping offline road graph extraction.")
    sys.exit(0)

MBTILES_PATH = "app/src/main/assets/cairo_giza.mbtiles"
OUT_PATH = "app/src/main/assets/cairo_roads_graph.json"

ALLOWED_KINDS = {
    "motorway", "trunk", "primary", "secondary", "tertiary",
    "unclassified", "residential", "living_street", "service", "road",
    "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link"
}

# Road speed weights (smaller factor = preferred main road)
KIND_WEIGHT = {
    "motorway": 0.70, "trunk": 0.75, "primary": 0.85,
    "secondary": 0.95, "tertiary": 1.05,
    "motorway_link": 0.90, "trunk_link": 0.95, "primary_link": 1.0,
    "secondary_link": 1.05, "tertiary_link": 1.1,
    "unclassified": 1.25, "residential": 1.35,
    "living_street": 1.5, "service": 1.6, "road": 1.3,
}

def tile_to_lonlat(tx, ty, zoom, px, py, extent):
    # Note: mapbox_vector_tile default y_coord_down=False unless specified
    n = 2.0 ** zoom
    lon = (tx + px / extent) / n * 360.0 - 180.0
    lat_rad = math.atan(math.sinh(math.pi * (1.0 - 2.0 * (ty + py / extent) / n)))
    lat = math.degrees(lat_rad)
    return lat, lon

def haversine_m(lat1, lon1, lat2, lon2):
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2.0) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2.0) ** 2
    return 2.0 * r * math.asin(min(1.0, math.sqrt(a)))

def main():
    if not os.path.exists(MBTILES_PATH):
        print(f"WARN: {MBTILES_PATH} not found; skipping road graph extraction.")
        return

    conn = sqlite3.connect(MBTILES_PATH)
    cur = conn.cursor()

    # Pick zoom 13 if present (good balance of real streets vs compact APK size), else max <= 13
    cur.execute("SELECT DISTINCT zoom_level FROM tiles WHERE zoom_level <= 13 ORDER BY zoom_level DESC LIMIT 1")
    row = cur.fetchone()
    if not row:
        print("WARN: No zoom <= 13 tiles found in MBTiles.")
        conn.close()
        return
    target_zoom = row[0]
    print(f"Extracting road graph from {MBTILES_PATH} at zoom {target_zoom}...")

    cur.execute("SELECT tile_column, tile_row, tile_data FROM tiles WHERE zoom_level = ?", (target_zoom,))
    tiles = cur.fetchall()
    conn.close()
    print(f"Found {len(tiles)} tiles at zoom {target_zoom}.")

    node_index = {}   # (lat_int, lon_int) -> node_id
    nodes = []        # [[lat, lon], ...]
    edge_best = {}    # (u, v) -> weighted_cost
    raw_dist = {}     # (u, v) -> distance_m

    def get_node(lat, lon):
        # Round to ~18m grid so segments from adjacent tiles & intersections snap together cleanly
        key = (round(lat * 6000), round(lon * 6000))
        idx = node_index.get(key)
        if idx is None:
            idx = len(nodes)
            node_index[key] = idx
            nodes.append([round(lat, 5), round(lon, 5)])
        return idx

    def process_line(coords, weight_factor, tx, ty, extent):
        if len(coords) < 2:
            return
        prev_id = None
        prev_lat = prev_lon = 0.0
        for px, py in coords:
            lat, lon = tile_to_lonlat(tx, ty, target_zoom, px, py, extent)
            nid = get_node(lat, lon)
            if prev_id is not None and prev_id != nid:
                d = haversine_m(prev_lat, prev_lon, lat, lon)
                if 1.0 <= d <= 5000.0:
                    w = round(d * weight_factor, 1)
                    a, b = (prev_id, nid) if prev_id < nid else (nid, prev_id)
                    if (a, b) not in edge_best or w < edge_best[(a, b)]:
                        edge_best[(a, b)] = w
                        raw_dist[(a, b)] = round(d, 1)
            prev_id = nid
            prev_lat, prev_lon = lat, lon

    for tx, tms_ty, data in tiles:
        # MBTiles stores TMS row (bottom-up); convert to XYZ row (top-down)
        ty = (1 << target_zoom) - 1 - tms_ty
        if data[:2] == b"\x1f\x8b":
            try:
                data = gzip.decompress(data)
            except Exception:
                continue
        try:
            decoded = mapbox_vector_tile.decode(data, y_coord_down=True)
        except Exception:
            continue
        streets = decoded.get("streets")
        if not streets:
            continue
        extent = float(streets.get("extent", 4096))
        for feat in streets.get("features", []):
            props = feat.get("properties") or {}
            kind = str(props.get("kind", "")).lower()
            if kind and kind not in ALLOWED_KINDS:
                continue
            wf = KIND_WEIGHT.get(kind, 1.2)
            geom = feat.get("geometry") or {}
            gtype = geom.get("type")
            coords = geom.get("coordinates")
            if gtype == "LineString" and coords:
                process_line(coords, wf, tx, ty, extent)
            elif gtype == "MultiLineString" and coords:
                for line in coords:
                    process_line(line, wf, tx, ty, extent)

    # Pack compact JSON: {"n":[lat0,lon0,lat1,lon1,...], "e":[u0,v0,d0,w0,...]}
    flat_nodes = []
    for lat, lon in nodes:
        flat_nodes.append(lat)
        flat_nodes.append(lon)
    flat_edges = []
    for (u, v), w in edge_best.items():
        d = raw_dist[(u, v)]
        flat_edges.append(u)
        flat_edges.append(v)
        flat_edges.append(int(round(d)))
        flat_edges.append(int(round(w)))

    os.makedirs(os.path.dirname(OUT_PATH), exist_ok=True)
    with open(OUT_PATH, "w", encoding="utf-8") as f:
        json.dump({"n": flat_nodes, "e": flat_edges}, f, separators=(",", ":"))

    size_mb = os.path.getsize(OUT_PATH) / (1024 * 1024)
    print(f"Wrote {OUT_PATH}: {len(nodes)} nodes, {len(edge_best)} edges ({size_mb:.2f} MB)")

if __name__ == "__main__":
    main()
