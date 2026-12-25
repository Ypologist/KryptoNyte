set here [file dirname [info script]]
set fp [open top r]
set top [string trim [read $fp]]
close $fp
read_liberty $::env(ASAP7_LIB)
read_verilog netlist.v
link_design $top
report_units
read_sdc $here/core.sdc
write_sdc constraints.sdc
check_setup -verbose > setup.rpt
report_check_types -max_slew -max_capacitance -violators > violations.rpt
set regs [all_registers]
set ins [all_inputs -no_clocks]
set outs [all_outputs]
puts "Inventory [llength $regs] registers [llength $ins] data_inputs [llength $outs] outputs"
proc paths {name args} {
  report_checks {*}$args -path_delay max -fields {fanout capacitance slew net} -digits 4 -no_line_splits > $name.rpt
}
paths overall
paths r2r -from $regs -to $regs
paths inputs -from $ins -to $regs
paths outputs -from $regs -to $outs
paths through -from $ins -to $outs
set mem {}
foreach p $outs {
  if {[regexp {^io_(dmem_|imem_|mem_|memAddr|memWrite|memMask|memValid|memMisaligned|if_pc_|fetchPc)} [get_full_name $p]]} {lappend mem $p}
}
if {[llength $mem] > 0} {paths memory -to $mem}
foreach group {control rename issue writeback} {
  set fp [open $group.cells r]
  set names [read $fp]
  close $fp
  if {[llength $names] > 0} {paths $group -from $regs -to [get_cells $names]}
}
report_checks -from $regs -to $regs -path_delay min -digits 4 -no_line_splits > hold.rpt
report_clock_min_period
report_worst_slack -max -digits 4
report_tns -digits 4
puts "Analysis complete"
