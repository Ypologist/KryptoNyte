"""Reuse the RV32I exact-ELF DUT adapter with a distinct RISCOF model name."""
from duoissuenyte.riscof_duoissuenyte import duoissuenyte


class deepnyte(duoissuenyte):
    __model__ = "DeepNyte"
