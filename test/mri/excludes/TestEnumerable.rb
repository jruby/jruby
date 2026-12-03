exclude :test_callcc, "Continuations are not supported"
exclude :test_first, "works - but output is not exactly 'unexpected break' as in MRI"
exclude :test_grep_optimization, "defines a singleton method on a Regexp, which is frozen since Ruby 4.1; CRuby's current test_enum.rb uses Class.new(Regexp) instead"
exclude :test_ruby_svar, "needs investigation"
