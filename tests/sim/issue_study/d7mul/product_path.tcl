# Diagnostic subset of R2R only. Run from the directory made by budget.py.
set d $::env(design)
read_liberty $::env(ASAP7_LIB)
read_verilog $d/netlist.v
link_design [string trim [exec cat $d/top]]
read_sdc [file normalize [file join [file dirname [info script]] .. .. .. .. physical_design asap7 core.sdc]]
proc registers {file} {
    set f [open $file]
    set names [read $f]
    close $f
    set cells [get_cells $names]
    if {[llength $cells] != [llength $names]} {error "Check cell list"}
    return $cells
}
report_checks -from [concat [registers products-chunks.cells] [registers products-carry.cells] [registers products-high.cells]] -to [registers results.cells] -path_delay max -fields {fanout capacitance slew net} -digits 4 -no_line_splits > select.rpt
puts "selection complete"
