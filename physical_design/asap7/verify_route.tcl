# Independent reload in a fresh OpenROAD process. Run in the route directory.
set here [file dirname [info script]]
read_liberty $::env(ASAP7_LIB)
read_db routed.odb
read_sdc $here/core.sdc
set_propagated_clock [all_clocks]
check_placement -verbose
if {![design_is_routed -verbose]} {error "Unrouted nets remain"}
read_spef routed.spef
report_parasitic_annotation -report_unannotated > reload.annotation
# OpenSTA also lists disconnected CTS load outputs and single-pin tie
# nets. Fail closed for partial annotation or any missing active driver.
set block [ord::get_db_block]
set fp [open reload.annotation r]
set expected -1
set partial -1
set unloaded 0
while {[gets $fp line] >= 0} {
  if {[regexp {^Found ([0-9]+) unannotated drivers?\.} $line -> expected]} {continue}
  if {[regexp {^Found ([0-9]+) partially unannotated drivers?\.} $line -> partial]} {continue}
  if {![regexp {^ ([^ /]+)/(\S+)$} $line -> inst pin]} {error "Inspect annotation: $line"}
  set net [[[$block findInst $inst] findITerm $pin] getNet]
  if {$net ne "NULL" && ([llength [$net getBTerms]] > 0 || [llength [$net getITerms]] != 1)} {
    error "Unannotated driver with load: $line"
  }
  incr unloaded
}
close $fp
if {$unloaded != $expected || $partial != 0} {error "Incomplete parasitic annotation"}
puts "Checked $unloaded unannotated outputs without loads"

check_setup -verbose > reload.setup
report_checks -from [all_registers] -to [all_registers] -path_delay max -digits 3 > reload.r2r
report_checks -from [all_registers] -to [all_registers] -path_delay min -digits 3 > reload.hold
report_checks -path_delay max -digits 3 > reload.max
report_checks -path_delay min -digits 3 > reload.min
report_check_types -max_slew -max_capacitance -violators > reload.drv
report_worst_slack -max -digits 3
report_worst_slack -min -digits 3
report_tns -digits 3
foreach mode {r2r max min hold} {
  foreach stage {extracted reload} {
    set fp [open $stage.$mode r]
    set s [read $fp]
    close $fp
    if {![regexp {([0-9.-]+)\s+slack \(} $s -> slack($stage)]} {
      error "Missing slack for $stage.$mode"
    }
  }
  if {abs($slack(extracted)-$slack(reload)) > 0.01} {
    error "SPEF reload disagrees for $mode"
  }
}
if {[file size reload.setup] != 0} {error "Review setup warnings in reload.setup"}
foreach net {VDD VSS} {
  check_power_grid -net $net -error_file $net.errors
}
puts "RELOAD done"
