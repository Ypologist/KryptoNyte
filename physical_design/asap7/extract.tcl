# Use SPEF readback for routed timing. Keep any residual errors visible.
global_connect
write_db routed.odb
write_def routed.def
define_process_corner -ext_model_index 0 X
extract_parasitics -ext_model_file $platform/rcx_patterns.rules
write_spef routed.spef
read_spef routed.spef
report_parasitic_annotation -report_unannotated > annotated.rpt
check_setup -verbose > setup.rpt
report_checks -from [all_registers] -to [all_registers] -path_delay min -digits 3 > extracted.hold
summarize extracted
report_wire_length -detailed_route -summary
puts "EXTRACTED done"
