OUTPUT_ARCH(riscv)
ENTRY(_start)
SECTIONS {
 . = 0x80000000;
 .text : { KEEP(*(.text.init)) *(.text .text.*) }
 .rodata : { *(.rodata .rodata.*) }
 .tohost 0x80040000 : { KEEP(*(.tohost)) }
 . = ALIGN(16);
 .data : { *(.data .data.*) }
 .preinit_array : { PROVIDE_HIDDEN(__preinit_array_start = .); KEEP(*(.preinit_array*)); PROVIDE_HIDDEN(__preinit_array_end = .); }
 .init_array : { PROVIDE_HIDDEN(__init_array_start = .); KEEP(*(SORT_BY_INIT_PRIORITY(.init_array.*))) KEEP(*(.init_array*)); PROVIDE_HIDDEN(__init_array_end = .); }
 .fini_array : { PROVIDE_HIDDEN(__fini_array_start = .); KEEP(*(SORT_BY_INIT_PRIORITY(.fini_array.*))) KEEP(*(.fini_array*)); PROVIDE_HIDDEN(__fini_array_end = .); }
 . = ALIGN(16);
 __global_pointer$ = . + 0x800;
 __bss_start = .;
 .bss (NOLOAD) : { *(.bss .bss.*) *(COMMON) }
 __bss_end = .;
 . = ALIGN(16);
 . += 0x1000;
 _end = .;
}
