# Some front ends create an unused supply for internal don't-care aliases.
# Never drop a connection. Refuse a nonempty implicit supply.
foreach name {zero_ one_} {
  set n [[ord::get_db_block] findNet $name]
  if {$n ne "NULL" && [$n getSigType] in {POWER GROUND}} {
    if {[llength [$n getITerms]] || [llength [$n getBTerms]] || [llength [$n getSWires]] || [$n getWire] ne "NULL"} {
      error "Implicit supply $name is in use"
    }
    puts "Removing empty net $name"
    odb::dbNet_destroy $n
  }
}
