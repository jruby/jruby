# Benchmark lookups of a constant that is repeatedly invalidated.
#
# When a constant is being invalidated repeatedly, any sites that
# access that constant should eventually bail out and use slow path
# logic for future accesses. Earlier versions of JRuby would never
# bail out of the optimized caching logic, causing them to forever
# churn through optimization and deoptimization if a constant never
# settled.

require 'benchmark/ips'

module Foo
  BAR = 1
  def self.get_constant
    x = BAR
    remove_const(:BAR)
    const_set(:BAR, x)
  end
end

$VERBOSE = false
Benchmark.ips do |bm|
  bm.report do |i|
    while i > 0
      i = i - 1
      Foo.get_constant
    end
  end
end