require_relative '../../spec_helper'
require_relative 'fixtures/classes'
require_relative 'shared/iterable_and_tolerating_size_increasing'

describe "Array#find_index" do
  it "returns the index of the first element == to object" do
    x = mock('3')
    def x.==(obj) 3 == obj; end

    [2, x, 3, 1, 3, 1].find_index(3).should == 1
    [2, 3.0, 3, x, 1, 3, 1].find_index(x).should == 1
  end

  it "returns 0 if first element == to object" do
    [2, 1, 3, 2, 5].find_index(2).should == 0
  end

  it "returns size-1 if only last element == to object" do
    [2, 1, 3, 1, 5].find_index(5).should == 4
  end

  it "returns nil if no element == to object" do
    [2, 1, 1, 1, 1].find_index(3).should == nil
  end

  it "compares an Integer with Float elements using Float#==" do
    [0.5, 1.0, 2.5].find_index(1).should == 1
    [0.5, 1.5, 2.5].find_index(1).should == nil
  end

  it "compares a Float with Integer elements using Integer#==" do
    [0, 1, 2].find_index(1.0).should == 1
    [0, 1, 2].find_index(1.5).should == nil
  end

  it "considers 0.0 and -0.0 equal" do
    [1.0, 0.0, 2.0].find_index(-0.0).should == 1
  end

  it "finds a NaN element only if it is the same object" do
    nan = Float::NAN
    [1.0, nan, 2.0].find_index(nan).should == 1
    [1.0, nan, 2.0].find_index(0.0 / 0.0).should == nil
  end

  it "uses a redefined Integer#==" do
    result = ArraySpecs.with_redefined_integer_equality { [1, 2, 3, 2].find_index(42) }
    result.should == 1
  end

  ruby_version_is "4.1" do
    it "starts searching at a non-negative offset" do
      [1, 2, 1, 2].find_index(1, offset: 1).should == 2
    end

    it "starts searching at a negative offset relative to the end" do
      [1, 2, 1, 2].find_index(2, offset: -2).should == 3
    end

    it "returns nil when the offset is outside the array" do
      array = [1, 2, 1, 2]

      array.find_index(1, offset: array.size).should == nil
      array.find_index(1, offset: -array.size - 1).should == nil
    end

    it "ignores the block if there is an argument and an offset" do
      -> {
        [4, 2, 1, 5, 1, 3].find_index(1, offset: 3) { |x| x < 2 }.should == 4
      }.should complain(/given block not used/)
    end

    it "starts calling the block at the offset" do
      [4, 2, 1, 5, 1, 3].find_index(offset: 3) { |x| x < 2 }.should == 4
      [4, 2, 1, 5, 1, 3].find_index(offset: -2) { |x| x < 2 }.should == 4
    end

    it "returns an Enumerator that starts at the offset when given only an offset" do
      enum = [4, 2, 1, 5, 1, 3].find_index(offset: 3)
      enum.should.instance_of?(Enumerator)
      enum.each { |x| x < 2 }.should == 4
    end

    it "converts the offset with #to_int" do
      offset = mock('offset')
      offset.should_receive(:to_int).and_return(1)
      [1, 2, 1, 2].find_index(1, offset: offset).should == 2
    end

    it "reads the size of the array after converting the offset" do
      array = [0, 1]
      offset = Object.new
      offset.define_singleton_method(:to_int) { array.concat([5] * 8); -3 }
      array.find_index(5, offset: offset).should == 7
    end

    it "raises a TypeError if the offset cannot be converted to an Integer" do
      -> { [1, 2].find_index(1, offset: nil) }.should.raise(TypeError)
      -> { [1, 2].find_index(1, offset: "1") }.should.raise(TypeError)
    end

    it "raises an ArgumentError for an unknown keyword" do
      -> { [1, 2].find_index(1, foo: 1) }.should.raise(ArgumentError, "unknown keyword: :foo")
    end

    it "treats a positional Hash as the object to search for" do
      [{ offset: 1 }, 1].find_index({ offset: 1 }).should == 0
    end

    it "does not take the offset from a positional Hash after the object" do
      -> { [1, 2, 1].find_index(1, { offset: 1 }) }.should.raise(ArgumentError)
    end
  end

  it "accepts a block instead of an argument" do
    [4, 2, 1, 5, 1, 3].find_index {|x| x < 2}.should == 2
  end

  it "ignores the block if there is an argument" do
    -> {
      [4, 2, 1, 5, 1, 3].find_index(5) {|x| x < 2}.should == 3
    }.should complain(/given block not used/)
  end

  describe "given no argument and no block" do
    it "produces an Enumerator" do
      [].find_index.should.instance_of?(Enumerator)
    end
  end

  it_behaves_like :array_iterable_and_tolerating_size_increasing, :find_index
end
