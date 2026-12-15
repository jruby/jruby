require_relative '../../../spec_helper'

describe "IO::Buffer#get_string" do
  before :each do
    @buffer = IO::Buffer.for("abcdefgh")
  end

  it "returns the whole buffer as a binary String" do
    string = @buffer.get_string
    string.should == "abcdefgh"
    string.encoding.should == Encoding::BINARY
  end

  it "returns the rest of the buffer from the given offset" do
    @buffer.get_string(2).should == "cdefgh"
    @buffer.get_string(8).should == ""
  end

  it "treats a nil offset as zero" do
    @buffer.get_string(nil, 2).should == "ab"
  end

  it "returns the given length from the given offset" do
    @buffer.get_string(2, 3).should == "cde"
  end

  it "uses the given encoding" do
    @buffer.get_string(0, 2, Encoding::UTF_8).encoding.should == Encoding::UTF_8
  end

  it "raises ArgumentError if the offset is bigger than the buffer" do
    -> { @buffer.get_string(9) }.should.raise(ArgumentError, "The given offset is bigger than the buffer size!")
  end

  it "raises ArgumentError if the range does not fit in the buffer" do
    -> { @buffer.get_string(0, 9) }.should.raise(
      ArgumentError, "Specified offset+length is bigger than the buffer size!"
    )
  end

  it "raises TypeError for an offset or length that is not an Integer" do
    -> { @buffer.get_string(1.5) }.should.raise(TypeError, "not an Integer")
    -> { @buffer.get_string(0, "1") }.should.raise(TypeError, "not an Integer")
  end

  it "raises ArgumentError for a negative offset or length" do
    -> { @buffer.get_string(-1) }.should.raise(ArgumentError, "Offset can't be negative!")
    -> { @buffer.get_string(0, -1) }.should.raise(ArgumentError, "Length can't be negative!")
  end
end
