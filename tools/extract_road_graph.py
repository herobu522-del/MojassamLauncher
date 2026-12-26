#!/usr/bin/env python3
"""
Extracts a CONNECTED driving road graph from app/src/main/assets/cairo_giza.mbtiles
(Shortbread vector tile schema, 'streets' layer) into app/src/main/assets/cairo_roads_graph.json.
Keeps only the largest connected component so offline A* routing ALWAYS finds a real road path!
"""
import collections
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
    "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link",
    "unclassified", "residential", "living_street", "road",
}

KIND_WEIGHT = {
    "motorway": 0.65, "trunk": 0.72, "primary": 0.82,
    "secondary": 0.94, "tertiary": 1.05,
    "motorway_link": 0.85, "trunk_link": 0.90, "primary_link": 0.98,
    "secondary_link": 1.05, "tertiary_link": 1.12,
    "unclassified": 1.12, "residential": 1.18,
    "living_street": 1.30, "road": 1.15,
}

def tile_to_lonlat(tx, ty, zoom, px, py, extent):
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

    cur.execute("SELECT DISTINCT zoom_level FROM tiles WHERE zoom_level <= 13 ORDER BY zoom_level DESC LIMIT 1")
    row = cur.fetchone()
    if not row:
        print("WARN: No zoom <= 13 tiles found in MBTiles.")
        conn.close()
        return
    target_zoom = row[0]
    print(f"Extracting CONNECTED road graph from {MBTILES_PATH} at zoom {target_zoom}...")

    cur.execute("SELECT tile_column, tile_row, tile_data FROM tiles WHERE zoom_level = ?", (target_zoom,))
    tiles = cur.fetchall()
    conn.close()

    # Coarser snapping grid (~35m cells) guarantees tile edges & nearby intersections connect!
    SNAP = 3000.0
    node_index = {}
    nodes = []
    edge_best = {}
    raw_dist = {}

    def get_node(lat, lon):
        key = (round(lat * SNAP), round(lon * SNAP))
        idx = node_index.get(key)
        if idx is None:
            idx = len(nodes)
            node_index[key] = idx
            nodes.append((round(lat, 5), round(lon, 5)))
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
                if 1.0 <= d <= 8000.0:
                    w = round(d * weight_factor, 1)
                    a, b = (prev_id, nid) if prev_id < nid else (nid, prev_id)
                    if (a, b) not in edge_best or w < edge_best[(a, b)]:
                        edge_best[(a, b)] = w
                        raw_dist[(a, b)] = round(d, 1)
            prev_id = nid
            prev_lat, prev_lon = lat, lon

    for tx, tms_ty, data in tiles:
        ty = (1 << target_zoom) - 1 - tms_ty
        if data[:2] == b"\x1f\x8b":
            try:
                data = gzip.decompress(data)
            except Exception:
                continue
        try:
            decoded = mapbox_vector_tile.decode(data, default_options={"y_coord_down": True})
        except TypeError:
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
            wf = KIND_WEIGHT.get(kind, 1.25)
            geom = feat.get("geometry") or {}
            gtype = geom.get("type")
            coords = geom.get("coordinates")
            if gtype == "LineString" and coords:
                process_line(coords, wf, tx, ty, extent)
            elif gtype == "MultiLineString" and coords:
                for line in coords:
                    process_line(line, wf, tx, ty, extent)

    print(f"Raw graph: {len(nodes)} nodes, {len(edge_best)} edges")

    # Build adjacency to find the LARGEST CONNECTED COMPONENT
    adj = collections.defaultdict(list)
    for (u, v) in edge_best.keys():
        adj[u].append(v)
        adj[v].append(u)

    visited = set()
    largest_comp = set()
    for start in list(adj.keys()):
        if start in visited:
            continue
        comp = []
        stack = [start]
        visited.add(start)
        while stack:
            cur_n = stack.pop()
            comp.append(cur_n)
            for nb in adj[cur_n]:
                if nb not in visited:
                    visited.add(nb)
                    stack.append(nb)
        if len(comp) > len(largest_comp):
            largest_comp = set(comp)

    # Re-index ONLY nodes belonging to the largest connected component
    old_to_new = {}
    final_nodes = []
    for old_id in sorted(largest_comp):
        old_to_new[old_id] = len(final_nodes) // 2
        lat, lon = nodes[old_id]
        final_nodes.append(lat)
        final_nodes.append(lon)

    final_edges = []
    edge_count = 0
    for (u, v), w in edge_best.items():
        if u in old_to_new and v in old_to_new:
            final_edges.append(old_to_new[u])
            final_edges.append(old_to_new[v])
            final_edges.append(int(round(raw_dist[(u, v)])))
            final_edges.append(int(round(w)))
            edge_count += 1

    os.makedirs(os.path.dirname(OUT_PATH), exist_ok=True)
    with open(OUT_PATH, "w", encoding="utf-8") as f:
        json.dump({"n": final_nodes, "e": final_edges}, f, separators=(",", ":"))

    size_mb = os.path.getsize(OUT_PATH) / (1024 * 1024)
    print(f"CONNECTED graph saved to {OUT_PATH}: {len(final_nodes)//2} nodes, {edge_count} edges ({size_mb:.2f} MB)")

if __name__ == "__main__":
    main()
