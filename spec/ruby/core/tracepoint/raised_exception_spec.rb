require_relative '../../spec_helper'
require_relative 'fixtures/classes'

describe 'TracePoint#raised_exception' do
  it 'returns value from exception raised on the :raise event' do
    raised_exception, error_result = nil
    trace = TracePoint.new(:raise) { |tp|
      next unless TracePointSpec.target_thread?
      raised_exception = tp.raised_exception
    }
    trace.enable do
      begin
        raise StandardError
      rescue => e
        error_result = e
      end
      raised_exception.should.equal?(error_result)
    end
  end

  it 'does not crash when an exception is raised into the main thread at exit' do
    ruby_exe(fixture(__FILE__, "raise_into_main_at_exit.rb"), args: "2>&1").should == "done\n"
  end

  it 'returns value from exception rescued on the :rescue event' do
    raised_exception, error_result = nil
    trace = TracePoint.new(:rescue) { |tp|
      next unless TracePointSpec.target_thread?
      raised_exception = tp.raised_exception
    }
    trace.enable do
      begin
        raise StandardError
      rescue => e
        error_result = e
      end
      raised_exception.should.equal?(error_result)
    end
  end
end
