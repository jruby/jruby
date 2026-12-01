exclude :test_extend_string, "attempts to instance_eval a frozen String, which breaks because we create singleton class (https://github.com/jruby/jruby/issues/8638)"
exclude :test_object_prepend, "work in progress"
exclude :test_singleton, "work in progress"
