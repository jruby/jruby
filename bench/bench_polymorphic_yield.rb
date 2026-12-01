# Benchmark yield to a constantly-changing block.
#
# This benchmark tests the performance of yielding to a polymorphic block
# which at the time of writing is anything more than two targets. This
# bench was created primarily to verify that polymorphic yields stop
# attempting to bind directly and only log that failure once.

require 'benchmark/ips'

def foo
  yield
end

Benchmark.ips do |bm|
  bm.report do |i|
    while i > 0
      i-=1
      foo {}
      foo {}
      foo {}
      foo {}
      foo {}
      foo {}
      foo {}
      foo {}
      foo {}
      foo {}
    end
  end
end