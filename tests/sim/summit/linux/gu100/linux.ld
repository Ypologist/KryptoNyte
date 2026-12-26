OUTPUT_ARCH(riscv)
ENTRY(_start)
PHDRS { text PT_LOAD FLAGS(5); data PT_LOAD FLAGS(6); }
SECTIONS {
  . = 0x2800000;
  .text : ALIGN(16) { KEEP(*(.text.start)) *(.text .text.*) } :text
  .rodata : ALIGN(16) { *(.rodata .rodata.*) } :text
  . = ALIGN(0x1000);
  .data : { *(.data .data.*) } :data
  .bss (NOLOAD) : { __bss_start = .; *(.bss .bss.* COMMON); __bss_end = .; } :data
  /DISCARD/ : { *(.comment) *(.eh_frame*) *(.riscv.attributes) }
}
