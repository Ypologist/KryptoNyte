# IntegerLane has no register endpoints. A virtual clock constrains only I/O.
set fp [open top r]
set name [string trim [read $fp]]
close $fp
read_liberty $::env(ASAP7_LIB)
read_verilog netlist.v
link_design $name
if {[llength [all_registers]] != 0} {error "Use normal clocked analysis for this module"}
report_units
create_clock -name reference -period 1000
set_input_delay 0 -clock reference [all_inputs]
set_input_transition 50 [all_inputs]
set_output_delay 0 -clock reference [all_outputs]
set_load 2 [all_outputs]
check_setup -verbose > setup.rpt
report_checks -from [all_inputs] -to [all_outputs] -path_delay max -fields {fanout capacitance slew net} -digits 4 -no_line_splits > overall.rpt
report_worst_slack -max
puts "Analysis complete"
