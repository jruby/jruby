require_relative '../../../spec_helper'

describe "IO::Buffer#set_string" do
  before :each do
    @buffer = IO::Buffer.new(8)
  end

  after :each do
    @buffer.free
  end

  it "copies the string to the start of the buffer and returns the number of bytes" do
    @buffer.set_string("abcd").should == 4
    @buffer.get_string(0, 4).should == "abcd"
  end

  it "copies the rest of the string from the string offset when the length is nil" do
    @buffer.set_string("abc", 2, nil, 1).should == 2
    @buffer.get_string(2, 2).should == "bc"
  end

  it "raises ArgumentError for a negative offset, length or string offset" do
    -> { @buffer.set_string("ab", -1) }.should.raise(ArgumentError, "Offset can't be negative!")
    -> { @buffer.set_string("ab", 0, -1) }.should.raise(ArgumentError, "Length can't be negative!")
    -> { @buffer.set_string("ab", 0, 1, -1) }.should.raise(ArgumentError, "Offset can't be negative!")
  end

  it "raises TypeError for an offset that is not an Integer" do
    offset = mock("offset")
    offset.should_not_receive(:to_int)
    -> { @buffer.set_string("ab", offset) }.should.raise(TypeError, "not an Integer")
  end

  it "does not read bytes before the start of a string that shares memory with a larger one" do
    string = "AAAASECRETXYZ".byteslice(4, 6)
    -> { @buffer.set_string(string, 0, 4, -4) }.should.raise(ArgumentError, "Offset can't be negative!")
    @buffer.get_string(0, 4).should == "\0" * 4
  end

  it "raises ArgumentError if the string offset is bigger than the string" do
    -> { @buffer.set_string("ab", 0, nil, 3) }.should.raise(
      ArgumentError, "The given source offset is bigger than the source itself!"
    )
  end

  it "raises ArgumentError if the string does not fit in the buffer" do
    -> { @buffer.set_string("abcd", 6) }.should.raise(
      ArgumentError, "Specified offset+length is bigger than the buffer size!"
    )
  end
end
