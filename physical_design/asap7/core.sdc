# Native ASAP7 NLDM units are ps and fF. The period is a common test point.
create_clock -name clk -period 1000.0 [get_ports clock]
set nonclock [all_inputs -no_clocks]
set_input_delay 0.0 -clock clk $nonclock
set_input_transition 50.0 $nonclock
set_output_delay 0.0 -clock clk [all_outputs]
set_load 2.0 [all_outputs]
