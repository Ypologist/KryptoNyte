# Supplemental energy comparison, separate from performance STA. Leave
# all input transitions, relative IO delays and output loads unchanged.
set here [file dirname [info script]]
read_liberty $::env(ASAP7_LIB)
read_verilog $::env(MAPPED)/netlist.v
link_design RiscvSimul
report_units
set sdc [open $here/../core.sdc r]
set changed [regsub -all -- {-period 1000\.0 } [read $sdc] {-period 2000.0 } settings]
close $sdc
if {$changed != 1} {error "Check power clock"}
eval $settings
write_sdc power.sdc
report_worst_slack -max -digits 4
set fp [open activity.txt r]
lassign [gets $fp] cycles expected
set num 0
set sources 0
while {[gets $fp line] >= 0} {
  lassign $line type name toggles high
  set activity [expr {double($toggles)/$cycles}]
  set duty [expr {double($high)/$cycles}]
  if {$type eq "input"} {
    set port [get_ports [list $name]]
    if {[llength $port] != 1} { error "Unmapped port $name" }
    set_power_activity -input_ports $port -activity $activity -duty $duty
    incr sources
  } elseif {$type eq "pin"} {
    set pin [get_pins [list $name]]
    if {[llength $pin] != 1} { error "Unmapped pin $name" }
    set_power_activity -pins $pin -activity $activity -duty $duty
  } else { error "Bad activity" }
  incr num
}
close $fp
if {$expected != $num || $sources != [llength [all_inputs -no_clocks]]} {error "Driver count"}
puts "Batch $cycles cycles, $num drivers including $sources non-clock inputs"
report_activity_annotation
report_power -digits 9
puts "Power complete"
