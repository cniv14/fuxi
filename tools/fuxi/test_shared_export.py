"""Fault injection at the real FXT2 writer, synthetic weights only."""
from contextlib import contextmanager
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import numpy as np

from shared_lm import Model


class Export(unittest.TestCase):
    def test_failed_write_and_collision(self):
        model = Model(list('_伏羲输入法'), 2, np.random.default_rng(5))
        open_file = Path.open
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp)/'user.bin'
            for fault in ('interrupt', 'short', 'corrupt'):
                @contextmanager
                def faulty(path, mode='r', *args, **kwargs):
                    with open_file(path, mode, *args, **kwargs) as stream:
                        if mode != 'xb':
                            yield stream
                            return
                        class Writer:
                            def write(self, data):
                                if fault == 'corrupt':
                                    return stream.write(b'X'+data[1:])
                                count = stream.write(data[:12])
                                if fault == 'interrupt':
                                    raise OSError('simulated disk full')
                                return count
                        yield Writer()
                with patch.object(Path, 'open', faulty), self.assertRaises(OSError):
                    model.export(output)
                self.assertEqual(list(Path(tmp).iterdir()), [])
            model.export(output)
            before = output.read_bytes()
            self.assertEqual(before[:4], b'FXT2')
            model.p['emb'][0, 0] += 1
            with self.assertRaises(FileExistsError):
                model.export(output)
            self.assertEqual(output.read_bytes(), before)
            self.assertEqual(list(Path(tmp).iterdir()), [output])
