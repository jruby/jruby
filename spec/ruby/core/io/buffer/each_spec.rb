require_relative '../../../spec_helper'

describe "IO::Buffer#each" do
  after :each do
    @buffer&.free
    @buffer = nil
  end

  it "yields the offset and value of each whole value of the given type" do
    @buffer = IO::Buffer.for("\x01\x02\x03\x04\x05".b)
    @buffer.each(:U16).to_a.should == [[0, 0x0102], [2, 0x0304]]
  end

  it "starts at the given offset" do
    @buffer = IO::Buffer.for("\x01\x02\x03\x04\x05".b)
    @buffer.each(:U16, 1).to_a.should == [[1, 0x0203], [3, 0x0405]]
  end

  it "raises ArgumentError if the offset is bigger than the buffer" do
    @buffer = IO::Buffer.new(4)
    -> { @buffer.each(:U8, 5).to_a }.should.raise(ArgumentError, "The given offset is bigger than the buffer size!")
  end

  ruby_version_is "4.1" do
    it "only iterates the memory resolved when it started, even if the slice grows" do
      @buffer = IO::Buffer.new(8)
      slice = @buffer.slice(0, 2)
      offsets = []
      slice.each(:U16) do |offset, _value|
        offsets << offset
        slice.resize(8)
      end.should.equal?(slice)
      offsets.should == [0]
    end
  end
end
