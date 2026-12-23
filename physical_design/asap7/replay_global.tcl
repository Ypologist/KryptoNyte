# Run from a physical directory. Recreate actual global routes from CTS.
# Reading a guide file alone does not restore global-routing parasitics.
set here [file dirname [info script]]
read_liberty $::env(ASAP7_LIB)
read_db cts.odb
read_sdc $here/core.sdc
source $::env(ORFS)/setRC.tcl
set_propagated_clock [all_clocks]
set_routing_layers -signal M2-M7 -clock M4-M7
set_global_routing_layer_adjustment M2-M7 0.25
source $here/empty_supply.tcl
global_route -guide_file replay.guide -congestion_iterations 30 -verbose
estimate_parasitics -global_routing
report_worst_slack -max -digits 3
report_worst_slack -min -digits 3
report_checks -from [all_registers] -to [all_registers] -path_delay min -digits 3 > replay.hold
report_checks -from [all_registers] -to [all_registers] -path_delay max -digits 3 > replay.setup
if {[info exists ::env(MAPPED)]} {
  foreach group {control rename issue writeback} {
    set fp [open [file join $::env(MAPPED) $group.cells] r]
    set names [read $fp]
    close $fp
    if {![llength $names]} {continue}
    set targets [get_cells $names]
    if {[llength $targets] != [llength $names]} {error "Missing $group registers"}
    report_checks -from [all_registers] -to $targets -path_delay max -digits 3 > replay.$group
  }
}
puts "REPLAY done"
