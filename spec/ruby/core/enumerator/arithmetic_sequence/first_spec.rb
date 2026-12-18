require_relative '../../../spec_helper'

describe "Enumerator::ArithmeticSequence#first" do
  it "returns the first element of the sequence" do
    1.step(10).first.should == 1
    (1..10).step.first.should == 1
    (1...10).step.first.should == 1
  end

  it "returns the first n elements when they grow beyond 64-bit integers" do
    1.step(by: 2**62).first(4).should == [1, 2**62 + 1, 2**63 + 1, 3 * 2**62 + 1]
    -1.step(by: -2**62).first(4).should == [-1, -2**62 - 1, -2**63 - 1, -3 * 2**62 - 1]
  end
end
