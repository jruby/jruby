# path and lineno must work without a Ruby frame
TracePoint.new(:raise) { |tp| [tp.path, tp.lineno] }.enable
t = Thread.new do
  sleep
ensure
  Thread.main.raise "boom"
end
Thread.pass until t.stop?
puts "done"
