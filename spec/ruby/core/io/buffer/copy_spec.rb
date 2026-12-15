require_relative '../../../spec_helper'

describe "IO::Buffer#copy" do
  before :each do
    @buffer = IO::Buffer.new(8)
  end

  after :each do
    @buffer.free
  end

  it "copies the whole source to the start of the buffer and returns the number of bytes" do
    @buffer.copy(IO::Buffer.for("abcd")).should == 4
    @buffer.get_string(0, 4).should == "abcd"
  end

  it "copies to the given offset" do
    @buffer.copy(IO::Buffer.for("ab"), 3)
    @buffer.get_string(3, 2).should == "ab"
  end

  it "copies the rest of the source from the source offset when the length is nil" do
    @buffer.copy(IO::Buffer.for("abcd"), 0, nil, 2).should == 2
    @buffer.get_string(0, 2).should == "cd"
  end

  it "raises TypeError if the source is not an IO::Buffer" do
    -> { @buffer.copy("abc") }.should.raise(TypeError, "wrong argument type String (expected IO::Buffer)")
    -> { @buffer.copy(1) }.should.raise(TypeError, "wrong argument type Integer (expected IO::Buffer)")
  end

  it "raises ArgumentError for a negative offset, length or source offset" do
    source = IO::Buffer.for("abcd")
    -> { @buffer.copy(source, -1) }.should.raise(ArgumentError, "Offset can't be negative!")
    -> { @buffer.copy(source, 0, -1) }.should.raise(ArgumentError, "Length can't be negative!")
    -> { @buffer.copy(source, 0, 1, -1) }.should.raise(ArgumentError, "Offset can't be negative!")
  end

  it "raises TypeError for an offset or length that is not an Integer" do
    source = IO::Buffer.for("abcd")
    -> { @buffer.copy(source, nil) }.should.raise(TypeError, "not an Integer")
    -> { @buffer.copy(source, 0, 1.5) }.should.raise(TypeError, "not an Integer")
  end

  it "raises ArgumentError if the source offset is bigger than the source" do
    -> { @buffer.copy(IO::Buffer.for("abcd"), 0, nil, 5) }.should.raise(
      ArgumentError, "The given source offset is bigger than the source itself!"
    )
  end

  it "raises ArgumentError if the copy does not fit in the buffer" do
    -> { @buffer.copy(IO::Buffer.for("abcd"), 6) }.should.raise(
      ArgumentError, "Specified offset+length is bigger than the buffer size!"
    )
  end
end
