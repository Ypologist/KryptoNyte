OUTPUT_ARCH(riscv)
ENTRY(_start)
PHDRS {
  text PT_LOAD FLAGS(5);
  data PT_LOAD FLAGS(6);
}
SECTIONS {
  . = 0x80000000;
  .text : { *(.text*) } :text
  . = 0x80000400;
  .data : { *(.data*) } :data
  .bss (NOLOAD) : { *(.bss*) } :data
  ASSERT(. <= 0x80001000, "scratchpad overflow")
}
