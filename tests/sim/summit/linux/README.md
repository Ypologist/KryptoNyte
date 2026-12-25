# Two-hart Linux test

Build in local, untracked directories. Set `OSBI` and `LINUX` to unpacked
OpenSBI 1.6 and Linux 6.12.60 sources. Use a path without spaces for `OBJ`.
Use LLVM/LLD 21.1.8, GNU RISC-V binutils if LLVM utilities are missing,
dtc, cpio and a static RV64 LP64D BusyBox (tested 1.37.0). Use absolute paths.

```sh
make -C "$OSBI" O="$OBJ/sbi" -j4 CC=clang LD=ld.lld PLATFORM=generic \
  PLATFORM_RISCV_XLEN=64 PLATFORM_RISCV_ISA=rv64imafdc_zicsr_zifencei \
  CROSS_COMPILE=riscv64-unknown-elf- FW_JUMP_FDT_OFFSET=0xf000000
make -C "$LINUX" ARCH=riscv LLVM=1 O="$OBJ/kernel" tinyconfig
"$LINUX/scripts/config" --file "$OBJ/kernel/.config" \
  --enable 64BIT --enable MMU --enable ARCH_RV64I \
  --enable SMP --set-val NR_CPUS 2 --enable FPU --enable RISCV_ISA_FALLBACK \
  --enable BLK_DEV_INITRD --enable RD_GZIP --enable BINFMT_ELF --enable BINFMT_SCRIPT \
  --enable DEVTMPFS --enable DEVTMPFS_MOUNT --enable PROC_FS --enable SYSFS \
  --enable TTY --enable PRINTK --enable SERIAL_8250 --enable SERIAL_8250_CONSOLE \
  --enable SERIAL_OF_PLATFORM --enable SERIAL_EARLYCON --enable RISCV_SBI
make -C "$LINUX" ARCH=riscv LLVM=1 O="$OBJ/kernel" olddefconfig
make -C "$LINUX" ARCH=riscv LLVM=1 O="$OBJ/kernel" CROSS_COMPILE=riscv64-unknown-elf- -j4 Image
v=tests/sim/summit/linux
bash "$v/build.sh" "$OBJ/platform" "$BUSYBOX"
bash "$v/boot.sh" "$SIM" "$OBJ/sbi/platform/generic/firmware/fw_jump.bin" \
  "$OBJ/kernel/arch/riscv/boot/Image" "$OBJ/platform" "$OBJ/boot"
```

The ROM passes the hart ID and device tree. OpenSBI runs at 0x80000000.
The uncompressed image is at 0x80200000 and the external initramfs at
0x88000000. The device tree at 0x8f000000 describes two harts, CLINT, PLIC
and a 16550-compatible UART. See the [Linux boot contract](https://docs.kernel.org/arch/riscv/boot.html).
The software timer advances once per four simulated cycles. It is separate
from any estimate of the physical clock.

Success requires both online CPUs, two tasks that check their pinned hart
and integer and floating-point answers, followed by the shell evaluating
an expression from received UART input. An echoed command cannot satisfy
the final marker. The initial ramdisk does not configure job control.
Use `EXTENDED=1` for the builder to add a verified double-precision matrix
product on each CPU and a BusyBox gzip/decompression byte comparison.
Never count a firmware banner as a Linux test pass.
