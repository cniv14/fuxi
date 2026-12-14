"""Convert the four-gram Fuxi Student checkpoint into a flat Android resource."""
import sys
import struct
from pathlib import Path
import numpy as np

dest = Path(__file__).resolve().parents[2] / "app/src/main/res/raw/fuxi_student.bin"
with np.load(sys.argv[1], allow_pickle=False) as model:
    keys = model["keys"]
    assert keys.dtype == np.uint32 and len(keys.shape) == 1
    assert model["counts"].shape == keys.shape and np.all(keys[1:] > keys[:-1])
    assert np.all(model["scale"] > 0)
    with dest.open("wb") as output:
        output.write(struct.pack("<4sI", b"FXS4", len(keys)))
        # Signed int binarySearch with the sign bit flipped preserves uint32 order.
        output.write((keys ^ np.uint32(0x80000000)).astype("<u4").tobytes())
        output.write(np.log1p(model["counts"].astype("<f4")).astype("<f4").tobytes())
        for key, shape in [("mean", (72,)), ("scale", (72,)), ("w", (72, 32)),
                           ("b", (32,)), ("v", (32,))]:
            value = model[key]
            assert value.shape == shape and np.isfinite(value).all()
            output.write(value.astype("<f4").tobytes())
