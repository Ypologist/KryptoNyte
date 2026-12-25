# Same mapped netlist and SDC as mapped.tcl. Every cell belongs to one group.
set design $::env(design)
read_liberty $::env(ASAP7_LIB)
read_verilog $design/netlist.v
link_design [string trim [exec cat $design/top]]
read_sdc [file dirname [info script]]/core.sdc
set regs [all_registers]
proc report {name to} {
    global regs
    report_checks -from $regs -to $to -path_delay max -fields {fanout capacitance slew net} -digits 4 -no_line_splits > $name.rpt
}
report r2r $regs
set n 0
foreach f [glob *.cells] {
    set fp [open $f r]
    set names [read $fp]
    close $fp
    set to [get_cells $names]
    if {[llength $to] != [llength $names]} {error "Unresolved register in $f"}
    incr n [llength $to]
    report [file rootname $f] $to
}
if {$n != [llength $regs]} {error "Unaccounted registers"}
puts "Budgets complete"
