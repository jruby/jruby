require_relative '../../spec_helper'

describe "ClosedQueueError" do
  it "is a top-level constant" do
    Object.const_defined?(:ClosedQueueError, false).should == true
    Thread::Queue.const_defined?(:ClosedQueueError, false).should == false
    ClosedQueueError.name.should == "ClosedQueueError"
  end
end
