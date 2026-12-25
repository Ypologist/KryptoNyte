# Load after the existing VScalar.mk from a product build. Reuse that
# archive unchanged. Keep the observer and its dependencies separate.
.PHONY: window-probe
window-probe:
	@case "$$(basename "$$PWD")" in \
	  mulflow_obj|flow64_obj) ! grep -q 'DPRODUCT_PAIR' VScalar.mk ;; \
	  muladd_obj|pair64_obj) grep -q 'DPRODUCT_PAIR' VScalar.mk ;; \
	  *) echo 'Need the per-lane mulflow, flow64, muladd or pair64 model' >&2; exit 1 ;; \
	esac
	$(CXX) $(CXXFLAGS) $(CPPFLAGS) -O3 -DPRODUCT_WINDOW_TRACE -c -o "$(OBS).o" "$(DRIVER)"
	$(LINK) $(LDFLAGS) "$(OBS).o" elf_loader.o memory.o $(VK_GLOBAL_OBJS) $(VM_PREFIX)__ALL.a $(VM_HIER_LIBS) $(LOADLIBES) $(LDLIBS) $(LIBS) $(SC_LIBS) -o "$(OBS)"
