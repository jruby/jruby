require_relative '../../spec_helper'
require_relative 'fixtures/classes'

describe 'TracePoint#enable' do
  describe 'without a block' do
    it 'returns false if trace was disabled' do
      called = false
      trace = TracePoint.new(:line) do |tp|
        next unless TracePointSpec.target_thread?
        called = true
      end

      line_event = true
      called.should == false

      ret = trace.enable
      begin
        ret.should == false
        line_event = true
        called.should == true
      ensure
        trace.disable
      end
    end

    it 'returns true if trace was already enabled' do
      called = false
      trace = TracePoint.new(:line) do |tp|
        next unless TracePointSpec.target_thread?
        called = true
      end

      line_event = true
      called.should == false

      ret = trace.enable
      begin
        ret.should == false

        trace.enable.should == true

        line_event = true
        called.should == true
      ensure
        trace.disable
        trace.should_not.enabled?
      end
    end

    it 'runs the hook on another thread while the hook is running on this thread' do
      main = Thread.current
      go = Queue.new
      thread = Thread.new { go.pop; TracePointSpec.test }
      joined = other = main_event = nil
      trace = TracePoint.new(:call) do |tp|
        if Thread.current == main && tp.method_id == :foo
          go << true
          joined = thread.join(5)
          main_event = [tp.event, tp.method_id]
        elsif Thread.current == thread && tp.method_id == :test
          other = [tp.event, tp.method_id]
        end
      end

      trace.enable
      begin
        TracePointSpec::B.new.foo
      ensure
        trace.disable
        go << true
        thread.join
      end

      joined.should == thread
      other.should == [:call, :test]
      main_event.should == [:call, :foo]
    end
  end

  describe 'with a block' do
    it 'enables the trace object within a block' do
      event_name = nil
      TracePoint.new(:line) do |tp|
        next unless TracePointSpec.target_thread?
        event_name = tp.event
      end.enable { event_name.should.equal?(:line) }
    end

    it 'enables the trace object only for the current thread' do
      threads = []
      trace = TracePoint.new(:line) do |tp|
        # Runs on purpose on any Thread
        threads << Thread.current
      end

      thread = nil
      trace.enable do
        line_event = true
        thread = Thread.new do
          event_in_other_thread = true
        end
        thread.join
      end

      threads = threads.uniq
      threads.should.include?(Thread.current)
      threads.should_not.include?(thread)
    end

    it 'traces every thread with target_thread: nil' do
      threads = []
      trace = TracePoint.new(:line) do |tp|
        # Runs on purpose on any Thread
        threads << Thread.current
      end

      thread = nil
      trace.enable(target_thread: nil) do
        line_event = true
        thread = Thread.new do
          event_in_other_thread = true
        end
        thread.join
      end

      threads = threads.uniq
      threads.should.include?(Thread.current)
      threads.should.include?(thread)
    end

    it 'traces the Fibers of the current thread' do
      events = []
      trace = TracePoint.new(:line) do |tp|
        events << [Thread.current, tp.lineno]
      end

      fiber_line = nil
      fiber = Fiber.new do
        fiber_line = __LINE__
      end
      trace.enable do
        fiber.resume
      end

      events.should.include?([Thread.current, fiber_line])
    end

    it 'lets another thread disable the trace object while the block runs' do
      trace = TracePoint.new(:line) {}
      entered = Queue.new
      leave = Queue.new
      thread = Thread.new do
        trace.enable do
          entered << true
          leave.pop
        end
      end

      begin
        entered.pop
        trace.disable.should == true
        trace.should_not.enabled?
      ensure
        leave << true
        thread.join
      end
    end

    it 'can accept arguments within a block but it should not yield arguments' do
      event_name = nil
      trace = TracePoint.new(:line) do |tp|
        next unless TracePointSpec.target_thread?
        event_name = tp.event
      end
      trace.enable do |*args|
        event_name.should.equal?(:line)
        args.should == []
      end
      trace.should_not.enabled?
    end

    it 'enables trace object on calling with a block if it was already enabled' do
      enabled = nil
      trace = TracePoint.new(:line) {}
      trace.enable
      begin
        trace.enable { enabled = trace.enabled? }
        enabled.should == true
      ensure
        trace.disable
      end
    end

    it 'returns the return value of the block' do
      trace = TracePoint.new(:line) {}
      trace.enable { 42 }.should == 42
    end

    it 'disables the trace object outside the block' do
      called = false
      trace = TracePoint.new(:line) do
        next unless TracePointSpec.target_thread?
        called = true
      end
      trace.enable {
        line_event = true
      }
      called.should == true
      trace.should_not.enabled?
    end
  end

  describe "when nested" do
    before do
      @path_prefix = ' '
    end

    it "enables both TracePoints but only calls the respective callbacks" do
      called = false
      first = TracePoint.new(:line) do |tp|
        next unless TracePointSpec.target_thread?
        called = true
      end

      all = []
      inspects = []
      second = TracePoint.new(:line) { |tp|
        next unless TracePointSpec.target_thread?
        all << tp
        inspects << tp.inspect
      }

      line = nil
      first.enable do
        second.enable do
          line = __LINE__
        end
      end

      all.uniq.should == [second]
      inspects.uniq.should == ["#<TracePoint:line#{@path_prefix}#{__FILE__}:#{line}>"]
      called.should == true
    end
  end

  describe "with multiple enabled TracePoints for the same event" do
    it "calls the most recently enabled TracePoint first" do
      order = []
      first = TracePoint.new(:class) do |tp|
        next unless TracePointSpec.target_thread?
        order << :first
      end
      second = TracePoint.new(:class) do |tp|
        next unless TracePointSpec.target_thread?
        order << :second
      end

      first.enable do
        second.enable do
          class TracePointSpec::C
          end
        end
      end

      order.should == [:second, :first]
    end
  end

  describe 'target: option' do
    before :each do
      ScratchPad.record []
    end

    it 'enables trace point for specific location' do
      trace = TracePoint.new(:call) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.method_id
      end

      obj = Object.new
      def obj.foo; end
      def obj.bar; end

      trace.enable(target: obj.method(:foo)) do
        obj.foo
        obj.bar
      end

      ScratchPad.recorded.should == [:foo]
    end

    it 'traces all the events triggered in specified location' do
      trace = TracePoint.new(:line, :call, :return, :b_call, :b_return) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.event
      end

      obj = Object.new
      def obj.foo
        bar
        -> {}.call
      end
      def obj.bar; end

      trace.enable(target: obj.method(:foo)) do
        obj.foo
      end

      ScratchPad.recorded.uniq.sort.should == [:call, :return, :b_call, :b_return, :line].sort
    end

    it 'does not trace events in nested locations' do
      trace = TracePoint.new(:call) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.method_id
      end

      obj = Object.new
      def obj.foo
        bar
      end
      def obj.bar
        baz
      end
      def obj.baz
      end

      trace.enable(target: obj.method(:foo)) do
        obj.foo
      end

      ScratchPad.recorded.should == [:foo]
    end

    it 'does not trace other methods defined on the same line' do
      trace = TracePoint.new(:call) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.method_id
      end

      obj = Object.new
      def obj.foo; end; def obj.bar; end

      trace.enable(target: obj.method(:foo)) do
        obj.bar
        obj.foo
      end

      ScratchPad.recorded.should == [:foo]
    end

    it "traces some events in nested blocks" do
      klass = Class.new do
        def foo
          1.times do
            1.times do
              bar do
              end
            end
          end
        end

        def bar(&blk)
          blk.call
        end
      end

      trace = TracePoint.new(:b_call) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.lineno
      end

      obj = klass.new
      _, lineno = obj.method(:foo).source_location

      trace.enable(target: obj.method(:foo)) do
        obj.foo
      end

      ScratchPad.recorded.should == (lineno+1..lineno+3).to_a
    end

    describe 'option value' do
      it 'accepts Method' do
        trace = TracePoint.new(:call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << tp.method_id
        end

        obj = Object.new
        def obj.foo; end

        trace.enable(target: obj.method(:foo)) do
          obj.foo
        end

        ScratchPad.recorded.should == [:foo]
      end

      it 'accepts UnboundMethod' do
        trace = TracePoint.new(:call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << tp.method_id
        end

        klass = Class.new do
          def foo; end
        end

        unbound_method = klass.instance_method(:foo)
        trace.enable(target: unbound_method) do
          klass.new.foo
        end

        ScratchPad.recorded.should == [:foo]
      end

      it 'accepts a Method defined with define_method' do
        trace = TracePoint.new(:call, :return, :b_call, :b_return) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << tp.event
        end

        obj = Class.new { define_method(:foo) {} }.new
        trace.enable(target: obj.method(:foo)) do
          obj.foo
        end

        ScratchPad.recorded.should == [:call, :b_call, :b_return, :return]
      end

      it 'accepts Proc' do
        trace = TracePoint.new(:b_call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << tp.lineno
        end

        block = proc {}
        _, lineno = block.source_location

        trace.enable(target: block) do
          block.call
        end

        ScratchPad.recorded.should == [lineno]
        lineno.should.is_a?(Integer)
      end
    end

    it "raises ArgumentError if target object cannot trigger specified event" do
      trace = TracePoint.new(:call) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.method_id
      end

      block = proc {}

      -> {
        trace.enable(target: block) do
          block.call # triggers :b_call and :b_return events
        end
      }.should.raise(ArgumentError, /can not enable any hooks/)
    end

    it "raises ArgumentError if passed not Method/UnboundMethod/Proc" do
      trace = TracePoint.new(:call) {}

      -> {
        trace.enable(target: Object.new) do
        end
      }.should.raise(ArgumentError, /specified target is not supported/)
    end

    it "accepts the target passed through a ruby2_keywords method" do
      trace = TracePoint.new(:call) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.method_id
      end

      obj = Object.new
      def obj.foo; end
      def obj.bar; end
      delegate = Class.new { ruby2_keywords def enable(tp, *args, &block) = tp.enable(*args, &block) }.new

      delegate.enable(trace, target: obj.method(:foo)) do
        obj.bar
        obj.foo
      end

      ScratchPad.recorded.should == [:foo]
    end

    it "does not accept a ruby2_keywords Hash that is not splatted" do
      trace = TracePoint.new(:call) {}

      obj = Object.new
      def obj.foo; end
      options = Class.new { ruby2_keywords def options(*args) = args.last }.new.options(target: obj.method(:foo))

      -> {
        trace.enable(options) do
        end
      }.should.raise(ArgumentError, /wrong number of arguments/)
    end

    context "nested enabling and disabling" do
      it "raises ArgumentError if trace point already enabled with target is re-enabled with target" do
        trace = TracePoint.new(:b_call) {}

        -> {
          trace.enable(target: -> {}) do
            trace.enable(target: -> {}) do
            end
          end
        }.should.raise(ArgumentError, /can't nest-enable a targett?ing TracePoint/)
      end

      it "raises ArgumentError if trace point already enabled without target is re-enabled with target" do
        trace = TracePoint.new(:b_call) {}

        -> {
          trace.enable do
            trace.enable(target: -> {}) do
            end
          end
        }.should.raise(ArgumentError, /can't nest-enable a targett?ing TracePoint/)
      end

      it "raises ArgumentError if trace point already enabled with target is re-enabled without target" do
        trace = TracePoint.new(:b_call) {}

        -> {
          trace.enable(target: -> {}) do
            trace.enable do
            end
          end
        }.should.raise(ArgumentError, /can't nest-enable a targett?ing TracePoint/)
      end

      it "raises ArgumentError if trace point already enabled with target is disabled with block" do
        trace = TracePoint.new(:b_call) {}

        -> {
          trace.enable(target: -> {}) do
            trace.disable do
            end
          end
        }.should.raise(ArgumentError, /can't disable a targett?ing TracePoint in a block/)
      end

      it "traces events when trace point with target is enabled in another trace point enabled without target" do
        trace_outer = TracePoint.new(:b_call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << :outer
        end

        trace_inner = TracePoint.new(:b_call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << :inner
        end

        target = -> {}

        trace_outer.enable do
          trace_inner.enable(target: target) do
            target.call
          end
        end

        ScratchPad.recorded.should == [:outer, :outer, :outer, :inner]
      end

      it "traces events when trace point with target is enabled in another trace point enabled with target" do
        trace_outer = TracePoint.new(:b_call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << :outer
        end

        trace_inner = TracePoint.new(:b_call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << :inner
        end

        target = -> {}

        trace_outer.enable(target: target) do
          trace_inner.enable(target: target) do
            target.call
          end
        end

        ScratchPad.recorded.should == [:inner, :outer]
      end

      it "traces events when trace point without target is enabled in another trace point enabled with target" do
        trace_outer = TracePoint.new(:b_call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << :outer
        end

        trace_inner = TracePoint.new(:b_call) do |tp|
          next unless TracePointSpec.target_thread?
          ScratchPad << :inner
        end

        target = -> {}

        trace_outer.enable(target: target) do
          trace_inner.enable do
            target.call
          end
        end

        ScratchPad.recorded.should == [:inner, :inner, :outer]
      end
    end
  end

  describe 'target_line: option' do
    before :each do
      ScratchPad.record []
    end

    it "traces :line events only on specified line of code" do
      trace = TracePoint.new(:line) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.lineno
      end

      target = -> {
        x = 1
        y = 2      # <= this line is target
        z = x + y
      }
      _, lineno = target.source_location
      target_line = lineno + 2

      trace.enable(target_line: target_line, target: target) do
        target.call
      end

      ScratchPad.recorded.should == [target_line]
    end

    it "raises ArgumentError if :target option isn't specified" do
      trace = TracePoint.new(:line) {}

      -> {
        trace.enable(target_line: 67) do
        end
      }.should.raise(ArgumentError, /only target_line is specified/)
    end

    it "raises ArgumentError if :line event isn't registered" do
      trace = TracePoint.new(:call) {}

      target = -> {
        x = 1
        y = 2     # <= this line is target
        z = x + y
      }
      _, lineno = target.source_location
      target_line = lineno + 2

      -> {
        trace.enable(target_line: target_line, target: target) do
        end
      }.should.raise(ArgumentError, /target_line is specified, but line event is not specified/)
    end

    it "raises ArgumentError if :target_line value is out of target code lines range" do
      trace = TracePoint.new(:line) {}

      -> {
        trace.enable(target_line: 1, target: -> { }) do
        end
      }.should.raise(ArgumentError, /can not enable any hooks/)
    end

    it "raises TypeError if :target_line value couldn't be coerced to Integer" do
      trace = TracePoint.new(:line) {}

      -> {
        trace.enable(target_line: Object.new, target: -> { }) do
        end
      }.should.raise(TypeError, /no implicit conversion of \w+? into Integer/)
    end

    it "raises RangeError if :target_line value does not fit in an unsigned int" do
      trace = TracePoint.new(:line) {}

      -> {
        trace.enable(target_line: 2**32, target: -> { }) do
        end
      }.should.raise(RangeError)
    end

    it "raises ArgumentError if :target_line value is negative" do
      trace = TracePoint.new(:line) {}

      -> {
        trace.enable(target_line: -2, target: -> { }) do
        end
      }.should.raise(ArgumentError, /can not enable any hooks/)
    end

    it "accepts value that could be coerced to Integer" do
      trace = TracePoint.new(:line) do |tp|
        next unless TracePointSpec.target_thread?
        ScratchPad << tp.lineno
      end

      target = -> {
        x = 1         #  <= this line is target
      }
      _, lineno = target.source_location
      target_line = lineno + 1

      trace.enable(target_line: target_line.to_r, target: target) do
        target.call
      end

      ScratchPad.recorded.should == [target_line]
    end
  end
end
