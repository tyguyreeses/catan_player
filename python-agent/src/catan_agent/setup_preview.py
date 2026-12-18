"""Offline TAG-rendered Catan setup slideshow; no dice, cards or future-game information."""
import json
from pathlib import Path
from urllib.parse import quote


def write_preview(path: Path, frames: list[dict], delay_ms: int) -> None:
    if len(frames) != 8 or delay_ms < 100:
        raise ValueError("Preview needs eight setup images and at least 100 ms between moves")
    if path.exists():
        raise FileExistsError(path)
    entries = []
    for i, frame in enumerate(frames, 1):
        image = Path(frame["image"])
        if not image.is_file():
            raise FileNotFoundError(image)
        entries.append({"src": quote(image.relative_to(path.parent).as_posix(), safe="/"),
                        "label": f"Placement {i}/8 — seat {frame['seat']} "
                                 f"({frame['method']}; settlement {frame['settlementVertexId']}, "
                                 f"road {frame['roadEdgeId']})"})
    data = json.dumps(entries, ensure_ascii=True).replace("<", "\\u003c")
    page = f"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Catan setup preview</title>
<style>body{{background:#1b2026;color:white;font:16px system-ui;text-align:center;margin:1em}}
img{{max-width:95vw;max-height:75vh;background:white;object-fit:contain}}
button{{font:inherit;margin:.5em;padding:.4em 1em}}</style></head>
<body><h1>Catan setup — TAG board</h1><p id="label"></p><img id="board" alt="TAG Catan board">
<div><button id="previous">Previous</button><button id="replay">Replay</button>
<button id="next">Next</button></div>
<p>Snake order: 0 → 1 → 2 → 3 → 3 → 2 → 1 → 0.
The last image is the complete board <strong>before the first dice roll</strong>.
Playback holds on that image; it does not advance the game.</p>
<script>const frames={data};const delay={delay_ms};let i=0,timer=null;
function show(n){{i=Math.max(0,Math.min(frames.length-1,n));
 document.getElementById('board').src=frames[i].src;
 document.getElementById('label').textContent=frames[i].label;}}
function stop(){{if(timer!==null)clearTimeout(timer);timer=null;}}
function advance(){{if(i<frames.length-1){{show(i+1);timer=setTimeout(advance,delay);}}else stop();}}
function replay(){{stop();show(0);timer=setTimeout(advance,delay);}}
document.getElementById('previous').onclick=()=>{{stop();show(i-1);}};
document.getElementById('next').onclick=()=>{{stop();show(i+1);}};
document.getElementById('replay').onclick=replay;replay();</script></body></html>"""
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(page)
