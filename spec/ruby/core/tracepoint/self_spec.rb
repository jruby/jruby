require_relative '../../spec_helper'
require_relative 'fixtures/classes'

describe 'TracePoint#self' do
  it 'return the trace object from event' do
    trace = nil
    TracePoint.new(:line) { |tp|
      next unless TracePointSpec.target_thread?
      trace = tp.self
    }.enable do
      trace.equal?(self).should == true
    end
  end

  it 'return the class object from a class event' do
    trace = nil
    TracePoint.new(:class) { |tp|
      next unless TracePointSpec.target_thread?
      trace = tp.self
    }.enable do
      class TracePointSpec::C
      end
    end
    trace.should.equal? TracePointSpec::C
  end

  it 'returns the receiver for :call and :return of a method defined with define_method, in the method\'s binding' do
    selves = []
    obj = Class.new { define_method(:foo) { |a| a } }.new
    TracePoint.new(:call, :return) { |tp|
      next unless TracePointSpec.target_thread?
      selves << [tp.event, tp.self, tp.binding.local_variable_defined?(:a)]
    }.enable do
      obj.foo(1)
    end

    selves.should == [[:call, obj, true], [:return, obj, true]]
  end

  it 'returns the receiver for :b_return and :return of a method defined with define_method left by return, in the method\'s binding' do
    events = []
    obj = Class.new do
      define_method(:foo) do |a|
        return a if a
        :not_reached
      end
    end.new
    _, line = obj.method(:foo).source_location
    TracePoint.new(:b_return, :return) { |tp|
      next unless TracePointSpec.target_thread?
      events << [tp.event, tp.lineno - line, tp.self, tp.binding.local_variable_defined?(:a)] if tp.path == __FILE__ && (line..line + 3).cover?(tp.lineno)
    }.enable do
      obj.foo(1)
    end

    events.should == [[:b_return, 1, obj, true], [:return, 1, obj, true]]
  end

  it 'returns the receiver for :return alone of a method defined with define_method, after it has been called many times' do
    selves = []
    obj = Class.new { define_method(:foo) { |a| a } }.new
    # Warm up, so an implementation with a JIT may run the method compiled
    100.times { obj.foo(1) }
    TracePoint.new(:return) { |tp|
      next unless TracePointSpec.target_thread?
      selves << [tp.self, tp.binding.local_variable_defined?(:a)]
    }.enable do
      obj.foo(1)
    end

    selves.should == [[obj, true]]
  end

  it 'returns the receiver for :return of a method defined with define_method when enabled during the call' do
    selves = []
    return_trace = TracePoint.new(:return) { |tp|
      next unless TracePointSpec.target_thread?
      selves << tp.self if tp.method_id == :foo
    }
    obj = Class.new { define_method(:foo) { |trace| trace&.enable; 1 } }.new
    100.times { obj.foo(nil) }
    # Another hook is already on when the call starts, and :return is enabled during it
    TracePoint.new(:line) {}.enable do
      obj.foo(return_trace)
    ensure
      return_trace.disable
    end

    selves.should == [obj]
  end
end
