# Invoke in an existing, verified mapped output directory.
set fp [open top r]
set name [string trim [read $fp]]
close $fp
read_liberty $::env(ASAP7_LIB)
read_verilog netlist.v
link_design $name
report_units
read_sdc $::env(PD)/core.sdc
set regs [all_registers]
foreach group {fetch rename execute integer retire window assist floating} {
  set name [file join $::env(GROUPS_OUT) $group]
  if {![file exists $name.cells]} {continue}
  set fp [open $name.cells]
  set dest [get_cells [read $fp]]
  close $fp
  puts "Capturing $group on [llength $dest] registers"
  report_checks -from $regs -to $dest -path_delay max -fields {fanout capacitance slew net} -digits 4 -no_line_splits > $name.rpt
}
puts "Grouped analysis complete"
