from pathlib import Path

root = Path(__file__).resolve().parents[1]
source = root / "operator/src/main/resources/crd"
chart = root / "charts/grantlapse/crds/generated"
assert {p.name: p.read_bytes() for p in source.glob("*.yaml")} == {
    p.name: p.read_bytes() for p in chart.glob("*.yaml")
}, "Helm CRDs must match the operator CRDs"
