exclude :test_iseq_compile_under_gc_stress_bug_21180, "uses RubyVM"
exclude :test_autoload_provided_while_another_fiber_checks_it, "a fiber autoloading a file another fiber on the same thread is loading gets a circular require warning instead of waiting"
