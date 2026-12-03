require_relative '../../spec_helper'
require_relative 'fixtures/classes'

describe 'TracePoint#defined_class' do
  it 'returns class or module of the method being called' do
    last_class_name = nil
    TracePoint.new(:call) do |tp|
      next unless TracePointSpec.target_thread?
      last_class_name = tp.defined_class
    end.enable do
      TracePointSpec::B.new.foo
      last_class_name.should.equal?(TracePointSpec::B)

      TracePointSpec::B.new.bar
      last_class_name.should.equal?(TracePointSpec::A)

      c = TracePointSpec::C.new
      last_class_name.should.equal?(TracePointSpec::C)

      c.foo
      last_class_name.should.equal?(TracePointSpec::B)

      c.bar
      last_class_name.should.equal?(TracePointSpec::A)
    end
  end

  it 'returns the singleton class for a singleton method' do
    obj = Object.new
    def obj.foo; end

    defined_class = nil
    TracePoint.new(:call) do |tp|
      next unless TracePointSpec.target_thread?
      defined_class = tp.defined_class
    end.enable do
      obj.foo
    end

    defined_class.should.equal?(obj.singleton_class)
  end

  it 'returns the prepended module for a method defined in it' do
    mod = Module.new { def foo; end }
    klass = Class.new { prepend mod }

    defined_class = nil
    TracePoint.new(:call) do |tp|
      next unless TracePointSpec.target_thread?
      defined_class = tp.defined_class
    end.enable do
      klass.new.foo
    end

    defined_class.should.equal?(mod)
  end

  it 'returns the class for a method defined in a class that prepends a module' do
    klass = Class.new do
      prepend Module.new
      def foo; end
    end

    defined_class = nil
    TracePoint.new(:call) do |tp|
      next unless TracePointSpec.target_thread?
      defined_class = tp.defined_class
    end.enable do
      klass.new.foo
    end

    defined_class.should.equal?(klass)
  end

  it 'returns nil outside a method' do
    defined_class = :unset
    TracePoint.new(:class) do |tp|
      next unless TracePointSpec.target_thread?
      defined_class = tp.defined_class
    end.enable do
      class TracePointSpec::DefinedClassOutsideMethod; end
    end

    defined_class.should == nil
  end
end
