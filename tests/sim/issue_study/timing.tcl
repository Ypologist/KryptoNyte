# Constrain the core alone. All time units are ns, output load is in fF.
read_liberty $::env(LIBERTY)
read_verilog $::env(NETLIST)
link_design $::env(TOP)
create_clock -name clk -period 10.0 [get_ports clock]
set inputs [get_ports {reset io_fetch_* io_mem_ready io_mem_error io_mem_rdata* io_byteWindow}]
set_input_delay 0.0 -clock clk $inputs
set_input_transition 0.05 $inputs
set_output_delay 0.0 -clock clk [all_outputs]
set_load 5.0 [all_outputs]
check_setup -verbose
puts "Overall setup path"
report_checks -path_delay max -digits 4
report_worst_slack -digits 4
puts "Register to register"
report_checks -from [all_registers] -to [all_registers] -path_delay max -digits 4
