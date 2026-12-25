# OpenROAD experiment on an existing mapped netlist. Run in an empty scratch directory.
set here [file dirname [info script]]
set platform $::env(ORFS)
set netlist $::env(NETLIST)
set top $::env(TOP)
set pdk $::env(ASAP7_LIB)
set ctsbuf BUFx4_ASAP7_75t_R

proc summarize {stage} {
  puts "STAGE $stage"
  report_design_area
  report_worst_slack -max -digits 3
  report_worst_slack -min -digits 3
  report_tns -digits 3
  report_checks -from [all_registers] -to [all_registers] -path_delay max -fields {fanout capacitance slew net} -digits 3 > $stage.r2r
  report_checks -path_delay max -fields {fanout capacitance slew net} -digits 3 > $stage.max
  report_checks -path_delay min -fields {fanout capacitance slew net} -digits 3 > $stage.min
  report_check_types -max_slew -max_capacitance -violators > $stage.drv
  write_db $stage.odb
}

read_liberty $pdk
read_lef $platform/lef/asap7_tech_1x_201209.lef
read_lef $platform/lef/asap7sc7p5t_28_R_1x_220121a.lef
read_verilog $netlist
link_design $top
read_sdc $here/core.sdc
report_units
source $platform/setRC.tcl
initialize_floorplan -utilization 32 -aspect_ratio 1 -core_space 2 -site asap7sc7p5t
source $platform/openRoad/make_tracks.tcl
source $platform/openRoad/pdn/global_connect.tcl
global_connect
tapcell -distance 25 -tapcell_master TAPCELL_ASAP7_75t_R -endcap_master TAPCELL_ASAP7_75t_R
global_connect
source $platform/openRoad/pdn/grid_strategy-M1-M2-M5-M6.tcl
pdngen
set_routing_layers -signal M2-M7 -clock M4-M7
set_global_routing_layer_adjustment M2-M7 0.25
place_pins -hor_layers M4 -ver_layers M5
set_dont_use {*x1p*_ASAP7* *xp*_ASAP7* SDF* ICG*}
global_placement -density 0.47 -pad_left 1 -pad_right 1 -routability_driven
estimate_parasitics -placement
repair_design
detailed_placement
check_placement -verbose
estimate_parasitics -placement
global_connect
summarize placed
clock_tree_synthesis -root_buf $ctsbuf -buf_list [list $ctsbuf BUFx8_ASAP7_75t_R] -repair_clock_nets
global_connect
set_propagated_clock [all_clocks]
detailed_placement
estimate_parasitics -placement
repair_timing -hold -allow_setup_violations -max_buffer_percent 10
detailed_placement
check_placement
estimate_parasitics -placement
global_connect
summarize cts
source $here/empty_supply.tcl
global_route -guide_file route.guide -congestion_iterations 30 -verbose
estimate_parasitics -global_routing
summarize global
if {[info exists ::env(GLOBAL_ONLY)] && $::env(GLOBAL_ONLY) eq "1"} {
  puts "GLOBAL done"
  exit
}
detailed_route -output_drc route.drc -output_guide_coverage route.coverage -droute_end_iter 40 -verbose 1
write_db routed.odb
write_def routed.def
if {![design_is_routed -verbose]} {error "Unrouted nets remain"}
puts "ROUTED connected"
source $here/extract.tcl
