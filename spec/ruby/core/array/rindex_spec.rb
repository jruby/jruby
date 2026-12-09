require_relative '../../spec_helper'
require_relative 'fixtures/classes'
require_relative '../enumerable/shared/enumeratorized'

# Modifying a collection while the contents are being iterated
# gives undefined behavior. See
# https://blade.ruby-lang.org/ruby-core/23633

describe "Array#rindex" do
  it "returns the first index backwards from the end where element == to object" do
    key = 3
    uno = mock('one')
    dos = mock('two')
    tres = mock('three')
    tres.should_receive(:==).any_number_of_times.and_return(false)
    dos.should_receive(:==).any_number_of_times.and_return(true)
    uno.should_not_receive(:==)
    ary = [uno, dos, tres]

    ary.rindex(key).should == 1
  end

  it "returns size-1 if last element == to object" do
    [2, 1, 3, 2, 5].rindex(5).should == 4
  end

  it "returns 0 if only first element == to object" do
    [2, 1, 3, 1, 5].rindex(2).should == 0
  end

  it "returns nil if no element == to object" do
    [1, 1, 3, 2, 1, 3].rindex(4).should == nil
  end

  it "compares an Integer with Float elements using Float#==" do
    [1.0, 0.5, 1.0, 2.5].rindex(1).should == 2
    [0.5, 1.5, 2.5].rindex(1).should == nil
  end

  it "compares a Float with Integer elements using Integer#==" do
    [1, 0, 1, 2].rindex(1.0).should == 2
    [0, 1, 2].rindex(1.5).should == nil
  end

  it "considers 0.0 and -0.0 equal" do
    [1.0, 0.0, 2.0].rindex(-0.0).should == 1
  end

  it "finds a NaN element only if it is the same object" do
    nan = Float::NAN
    [nan, 1.0, nan, 2.0].rindex(nan).should == 2
    [nan, 1.0, nan, 2.0].rindex(0.0 / 0.0).should == nil
  end

  it "uses a redefined Integer#==" do
    result = ArraySpecs.with_redefined_integer_equality { [1, 2, 3, 2, 1].rindex(42) }
    result.should == 3
  end

  ruby_version_is "4.1" do
    it "starts searching backward at a non-negative offset" do
      [1, 2, 1, 2].rindex(1, offset: 1).should == 0
      [1, 2, 1, 2].rindex(1, offset: 3).should == 2
    end

    it "starts searching at a negative offset relative to the end" do
      [1, 2, 1, 2].rindex(2, offset: -2).should == 1
    end

    it "clamps an offset past the end of the array" do
      array = [1, 2, 1, 2]
      array.rindex(1, offset: array.size).should == 2
    end

    it "returns nil when a negative offset is before the start of the array" do
      array = [1, 2, 1, 2]
      array.rindex(1, offset: -array.size - 1).should == nil
    end

    it "ignores the block if there is an argument and an offset" do
      -> {
        [4, 2, 1, 5, 1, 3].rindex(1, offset: 2) { |x| x < 2 }.should == 2
      }.should complain(/given block not used/)
    end

    it "starts calling the block at the offset" do
      [4, 2, 1, 5, 1, 3].rindex(offset: 3) { |x| x < 2 }.should == 2
      [4, 2, 1, 5, 1, 3].rindex(offset: -3) { |x| x < 2 }.should == 2
    end

    it "returns an Enumerator that starts at the offset when given only an offset" do
      enum = [4, 2, 1, 5, 1, 3].rindex(offset: 3)
      enum.should.instance_of?(Enumerator)
      enum.each { |x| x < 2 }.should == 2
    end

    it "converts the offset with #to_int" do
      offset = mock('offset')
      offset.should_receive(:to_int).and_return(1)
      [1, 2, 1, 2].rindex(1, offset: offset).should == 0
    end

    it "starts at the end of the array if converting the offset shrinks it" do
      array = Array.new(10, 0)
      offset = Object.new
      offset.define_singleton_method(:to_int) { array.pop(8); 5 }
      array.rindex(0, offset: offset).should == 1
    end

    it "raises a TypeError if the offset cannot be converted to an Integer" do
      -> { [1, 2].rindex(1, offset: nil) }.should.raise(TypeError)
      -> { [1, 2].rindex(1, offset: "1") }.should.raise(TypeError)
    end

    it "raises an ArgumentError for an unknown keyword" do
      -> { [1, 2].rindex(1, foo: 1) }.should.raise(ArgumentError, "unknown keyword: :foo")
    end

    it "treats a positional Hash as the object to search for" do
      [{ offset: 1 }, 1].rindex({ offset: 1 }).should == 0
    end

    it "does not take the offset from a positional Hash after the object" do
      -> { [1, 2, 1].rindex(1, { offset: 1 }) }.should.raise(ArgumentError)
    end
  end

  it "returns correct index even after delete_at" do
    array = ["fish", "bird", "lion", "cat"]
    array.delete_at(0)
    array.rindex("lion").should == 1
  end

  it "properly handles empty recursive arrays" do
    empty = ArraySpecs.empty_recursive_array
    empty.rindex(empty).should == 0
    empty.rindex(1).should == nil
  end

  it "properly handles recursive arrays" do
    array = ArraySpecs.recursive_array
    array.rindex(1).should == 0
    array.rindex(array).should == 7
  end

  it "accepts a block instead of an argument" do
    [4, 2, 1, 5, 1, 3].rindex { |x| x < 2 }.should == 4
  end

  it "ignores the block if there is an argument" do
    -> {
      [4, 2, 1, 5, 1, 3].rindex(5) { |x| x < 2 }.should == 3
    }.should complain(/given block not used/)
  end

  it "rechecks the array size during iteration" do
    ary = [4, 2, 1, 5, 1, 3]
    seen = []
    ary.rindex { |x| seen << x; ary.clear; false }

    seen.should == [3]
  end

  it "tolerates increasing an array size during iteration" do
    array = [:a, :b, :c]
    ScratchPad.record []
    i = 0

    array.rindex do |e|
      ScratchPad << e
      array.prepend i if i < 100
      i += 1
      false
    end

    ScratchPad.recorded.should == [:c, :a, 1]
  end

  describe "given no argument and no block" do
    it "produces an Enumerator" do
      enum = [4, 2, 1, 5, 1, 3].rindex
      enum.should.instance_of?(Enumerator)
      enum.each { |x| x < 2 }.should == 4
    end
  end

  it_behaves_like :enumeratorized_with_unknown_size, :bsearch, [1,2,3]
end
