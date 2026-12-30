require_relative '../../spec_helper'
require_relative 'fixtures/classes'

describe 'TracePoint#event' do
  it 'returns the type of event' do
    event_name = nil
    TracePoint.new(:end, :call) do |tp|
      next unless TracePointSpec.target_thread?
      event_name = tp.event
    end.enable do
      TracePointSpec.test
      event_name.should.equal?(:call)

      TracePointSpec::B.new.foo
      event_name.should.equal?(:call)

      class TracePointSpec::B; end
      event_name.should.equal?(:end)
    end

  end

  it 'returns :b_call and :b_return for a lambda' do
    events = []
    lambda = -> { 1 }
    _, line = lambda.source_location
    TracePoint.new(:b_call, :b_return) do |tp|
      next unless TracePointSpec.target_thread?
      events << tp.event if tp.lineno == line
    end.enable do
      lambda.call
    end

    events.should == [:b_call, :b_return]
  end

  it 'returns :call and :return around :b_call and :b_return for a method defined with define_method' do
    events = []
    klass = Class.new do
      define_method(:foo) do
        [1].each { }
      end
    end
    _, line = klass.instance_method(:foo).source_location
    TracePoint.new(:call, :return, :b_call, :b_return) do |tp|
      next unless TracePointSpec.target_thread?
      events << [tp.event, tp.lineno - line] if tp.path == __FILE__ && (line..line + 2).cover?(tp.lineno)
    end.enable do
      klass.new.foo
    end

    events.should == [[:call, 0], [:b_call, 0], [:b_call, 1], [:b_return, 1], [:b_return, 2], [:return, 2]]
  end

  it 'returns no :call or :return for a method defined with define_method called with the wrong number of arguments' do
    events = []
    obj = Class.new { define_method(:foo) { |a| a } }.new
    TracePoint.new(:call, :return) do |tp|
      next unless TracePointSpec.target_thread?
      events << tp.event if tp.method_id == :foo
    end.enable do
      -> { obj.foo }.should.raise(ArgumentError)
      obj.foo(1)
    end

    events.should == [:call, :return]
  end

  it 'returns :call and :return for a method defined with define_method in an ensure clause' do
    events = []
    klass = Class.new do
      begin
        define_method(:bar) { }
      ensure
        define_method(:foo) { }
      end
    end
    TracePoint.new(:call, :return) do |tp|
      next unless TracePointSpec.target_thread?
      events << tp.event if tp.method_id == :foo
    end.enable do
      klass.new.foo
    end

    events.should == [:call, :return]
  end

  it 'returns nested :call and :return for a recursive method defined with define_method' do
    events = []
    klass = Class.new do
      define_method(:foo) { |n| foo(n - 1) if n > 0 }
    end
    _, line = klass.instance_method(:foo).source_location
    TracePoint.new(:call, :return, :b_call, :b_return) do |tp|
      next unless TracePointSpec.target_thread?
      events << tp.event if tp.path == __FILE__ && tp.lineno == line
    end.enable do
      klass.new.foo(1)
    end

    events.should == [:call, :b_call, :call, :b_call, :b_return, :return, :b_return, :return]
  end

  it 'returns only :return for a method defined with define_method when enabled during the call, even if its block runs again as a proc' do
    events = []
    trace = TracePoint.new(:call, :return) do |tp|
      next unless TracePointSpec.target_thread?
      events << [tp.event, (tp.return_value if tp.event == :return)] if tp.method_id == :foo
    end
    body = nil
    body = proc { |n| trace.enable if n == 0; n == 0 ? [body.call(1)] : :leaf }
    obj = Class.new { define_method(:foo, &body) }.new
    begin
      obj.foo(0)
    ensure
      trace.disable
    end

    events.should == [[:return, [:leaf]]]
  end
end
