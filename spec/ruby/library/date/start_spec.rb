require_relative '../../spec_helper'
require 'date'

describe "Date#start" do
  it "returns the Julian Day Number of the calendar reform as a Float" do
    Date.new(2000, 1, 1).start.should.eql?(2299161.0)
    Date.new(2000, 1, 1, Date::ENGLAND).start.should.eql?(2361222.0)
    Date.new(2000, 1, 1, 2300000).start.should.eql?(2300000.0)
    DateTime.new(2000, 1, 1, 0, 0, 0, 0, Date::ENGLAND).start.should.eql?(2361222.0)
  end

  it "returns -Infinity for the proleptic Gregorian calendar" do
    Date.new(2000, 1, 1, Date::GREGORIAN).start.should.eql?(-Float::INFINITY)
    Date.new(2000, 1, 1).gregorian.start.should.eql?(-Float::INFINITY)
  end

  it "returns Infinity for the proleptic Julian calendar" do
    Date.new(2000, 1, 1, Date::JULIAN).start.should.eql?(Float::INFINITY)
    Date.new(2000, 1, 1).julian.start.should.eql?(Float::INFINITY)
  end
end
