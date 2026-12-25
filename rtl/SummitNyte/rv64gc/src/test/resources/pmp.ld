OUTPUT_ARCH(riscv)
ENTRY(_start)
SECTIONS
{
  . = 0x80000000;
  .text : { *(.text.init) *(.text .text.*) }
  . = 0x80002000;
  .pmpdata : { *(.pmpdata) }
  . = 0x80003000;
  .napot : { *(.napot) }
  .tohost : { KEEP(*(.tohost)) }
  .bss (NOLOAD) : { *(.bss .bss.*) *(COMMON) }
  . = ALIGN(16);
  . += 4096;
  stack_top = .;
  PROVIDE(__global_pointer$ = 0x80000800);
}
